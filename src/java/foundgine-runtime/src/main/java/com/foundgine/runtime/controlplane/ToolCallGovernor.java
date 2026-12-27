package com.foundgine.runtime.controlplane;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.runtime.controlplane.approvals.ApprovalRequest;
import com.foundgine.runtime.controlplane.approvals.IApprovalStore;
import com.foundgine.runtime.controlplane.auditlog.AuditEvent;
import com.foundgine.runtime.controlplane.auditlog.IAuditLog;
import com.foundgine.runtime.controlplane.policygateway.IPolicyGateway;
import com.foundgine.runtime.controlplane.policygateway.PolicyDecision;
import com.foundgine.runtime.controlplane.riskscoring.CompositeRiskScorer;
import com.foundgine.runtime.controlplane.toolregistry.IToolRegistry;
import com.foundgine.runtime.controlplane.toolregistry.ToolDescriptor;
import com.foundgine.runtime.routing.IRoutingEngine;
import com.foundgine.runtime.routing.RoutingContext;

import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Java implementation corresponding to {@code Foundgine.Runtime.ControlPlane.ToolCallGovernor}.
 *
 * <p>Governs a single tool call end to end: looks the tool up in the registry, scores its risk,
 * evaluates policy, and either denies it, opens a human approval request, or routes it to a {@code
 * TaskContract} — auditing every step along the way. This sits in front of {@code
 * Foundgine.Providers.Tools.MCP} (not included in this module); it does not call {@code FoundgineEngine} or
 * participate in the compile/authorize/execute pipeline. An unknown or non-active tool is always
 * denied.
 *
 * <p><b>Java implementation note:</b> C#'s {@code $"..."} interpolated audit summaries (e.g. {@code $"Risk
 * tier {riskScore.Tier} (value {riskScore.Value:F2})..."}) are implemented with {@link String#format}
 * using {@code %.2f} for the C# {@code F2} numeric format specifier.
 */
public final class ToolCallGovernor {
    private final IToolRegistry registry;
    private final CompositeRiskScorer riskScorer;
    private final IPolicyGateway policyGateway;
    private final IApprovalStore approvals;
    private final IRoutingEngine routing;
    private final IAuditLog auditLog;

    public ToolCallGovernor(
            IToolRegistry registry,
            CompositeRiskScorer riskScorer,
            IPolicyGateway policyGateway,
            IApprovalStore approvals,
            IRoutingEngine routing,
            IAuditLog auditLog) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.riskScorer = Objects.requireNonNull(riskScorer, "riskScorer");
        this.policyGateway = Objects.requireNonNull(policyGateway, "policyGateway");
        this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.routing = Objects.requireNonNull(routing, "routing");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
    }

    public ToolCallGovernanceResult govern(String toolName, SecurityExecutionContext security) {
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("toolName is required.");
        }
        Objects.requireNonNull(security, "security");

        var tool = registry.tryGet(toolName).orElse(null);
        if (tool == null || tool.status() != ToolDescriptor.ToolStatus.ACTIVE) {
            var reason = "Tool '" + toolName + "' is not registered or is not active.";
            audit(AuditEvent.AuditCategory.DENIED, toolName, security, "unregistered", reason);
            return new ToolCallGovernanceResult(
                    PolicyDecision.PolicyOutcome.DENY, reason, null, null);
        }

        var riskScore = riskScorer.score(toolName, security);
        audit(
                AuditEvent.AuditCategory.RISK_SCORED,
                toolName,
                security,
                security.authorityCachePartition(),
                "Risk tier "
                        + riskScore.tier()
                        + " (value "
                        + String.format("%.2f", riskScore.value())
                        + ") from "
                        + riskScore.signals().size()
                        + " signal(s).");

        var decision = policyGateway.evaluate(tool, security, riskScore);
        audit(
                AuditEvent.AuditCategory.POLICY_EVALUATED,
                toolName,
                security,
                security.authorityCachePartition(),
                "Policy '"
                        + decision.policyId()
                        + "' -> "
                        + decision.outcome()
                        + ": "
                        + decision.reason());

        return switch (decision.outcome()) {
            case DENY -> {
                audit(
                        AuditEvent.AuditCategory.DENIED,
                        toolName,
                        security,
                        security.authorityCachePartition(),
                        decision.reason());
                yield new ToolCallGovernanceResult(
                        PolicyDecision.PolicyOutcome.DENY, decision.reason(), null, null);
            }
            case REQUIRE_APPROVAL -> {
                var approval = approvals.create(approvalFingerprint(toolName, security), 1);
                audit(
                        AuditEvent.AuditCategory.APPROVAL_REQUESTED,
                        toolName,
                        security,
                        security.authorityCachePartition(),
                        "Approval '"
                                + approval.approvalId()
                                + "' opened ("
                                + approval.requiredApprovals()
                                + " required).");
                yield new ToolCallGovernanceResult(
                        PolicyDecision.PolicyOutcome.REQUIRE_APPROVAL,
                        decision.reason(),
                        null,
                        approval);
            }
            case ALLOW -> {
                var routingContext = new RoutingContext(toolName, security, riskScore, null);
                var contract = routing.route(routingContext);
                audit(
                        AuditEvent.AuditCategory.ROUTED,
                        toolName,
                        security,
                        security.authorityCachePartition(),
                        "Routed as "
                                + contract.mode()
                                + "/"
                                + contract.runtime()
                                + "/"
                                + contract.worker()
                                + " (task '"
                                + contract.taskId()
                                + "').");
                yield new ToolCallGovernanceResult(
                        PolicyDecision.PolicyOutcome.ALLOW, decision.reason(), contract, null);
            }
        };
    }

    /**
     * Resumes a call that was previously placed in {@link
     * PolicyDecision.PolicyOutcome#REQUIRE_APPROVAL} once its {@link ApprovalRequest} reaches
     * {@link ApprovalRequest.ApprovalStatus#GRANTED}. Routing only happens here, after a human has
     * signed off — never during the initial request-approval step.
     *
     * <p>An approval is usable once, only for the tool and caller (subject, tenant, audience, resource scope) it was
     * opened for, and only if the tool is still active and policy does not now deny it. The caller's own grant does
     * not count. It does not cover call arguments: the governor never sees them.
     */
    public ToolCallGovernanceResult resumeAfterApproval(
            String toolName, SecurityExecutionContext security, String approvalId) {
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("toolName is required.");
        }
        Objects.requireNonNull(security, "security");
        if (approvalId == null || approvalId.isBlank()) {
            throw new IllegalArgumentException("approvalId is required.");
        }

        var approval =
                approvals
                        .tryGet(approvalId)
                        .orElseThrow(
                                () ->
                                        new NoSuchElementException(
                                                "No approval request '"
                                                        + approvalId
                                                        + "' exists."));

        audit(
                AuditEvent.AuditCategory.APPROVAL_DECIDED,
                toolName,
                security,
                security.authorityCachePartition(),
                "Approval '" + approvalId + "' is '" + approval.status() + "'.");

        if (approval.status() != ApprovalRequest.ApprovalStatus.GRANTED) {
            return refuse(toolName, security, approval,
                    "Approval '" + approvalId + "' is '" + approval.status() + "', not granted.");
        }

        if (!approval.requestFingerprint().equals(approvalFingerprint(toolName, security))) {
            return refuse(toolName, security, approval,
                    "Approval '" + approvalId + "' was not opened for this tool and caller.");
        }

        long approvers = approval.grants().stream()
                .filter(g -> g.granted() && !security.subject().equals(g.approverId()))
                .map(ApprovalRequest.ApprovalGrant::approverId)
                .distinct()
                .count();
        if (approvers < approval.requiredApprovals()) {
            return refuse(toolName, security, approval, "Approval '" + approvalId + "' needs "
                    + approval.requiredApprovals() + " approver(s) other than the caller.");
        }

        var tool = registry.tryGet(toolName).orElse(null);
        if (tool == null || tool.status() != ToolDescriptor.ToolStatus.ACTIVE) {
            return refuse(toolName, security, approval,
                    "Tool '" + toolName + "' is not registered or is not active.");
        }

        var riskScore = riskScorer.score(toolName, security);
        var decision = policyGateway.evaluate(tool, security, riskScore);
        if (decision.outcome() == PolicyDecision.PolicyOutcome.DENY) {
            return refuse(toolName, security, approval, decision.reason());
        }

        // Last check: only a call that would otherwise proceed spends the approval.
        if (!approvals.tryConsume(approvalId)) {
            return refuse(toolName, security, approval, "Approval '" + approvalId + "' has already been used.");
        }

        var routingContext = new RoutingContext(toolName, security, riskScore, null);
        var contract = routing.route(routingContext);
        audit(
                AuditEvent.AuditCategory.ROUTED,
                toolName,
                security,
                security.authorityCachePartition(),
                "Routed after approval as "
                        + contract.mode()
                        + "/"
                        + contract.runtime()
                        + "/"
                        + contract.worker()
                        + " (task '"
                        + contract.taskId()
                        + "').");

        return new ToolCallGovernanceResult(
                PolicyDecision.PolicyOutcome.ALLOW,
                "Approved by human reviewer.",
                contract,
                approval);
    }

    private ToolCallGovernanceResult refuse(
            String toolName, SecurityExecutionContext security, ApprovalRequest approval, String reason) {
        audit(AuditEvent.AuditCategory.DENIED, toolName, security, security.authorityCachePartition(), reason);
        return new ToolCallGovernanceResult(PolicyDecision.PolicyOutcome.DENY, reason, null, approval);
    }

    // Length-prefixed so no field can spill into its neighbour. The warrant digest is left out on purpose:
    // a refreshed warrant must not orphan a pending approval, and policy is evaluated again on resume.
    private static String approvalFingerprint(String toolName, SecurityExecutionContext security) {
        var canonical = new StringBuilder();
        for (String value : new String[] {
            toolName, security.subject(), security.tenant(), security.audience(), security.resourceScope()}) {
            canonical.append(value == null ? "-;" : value.length() + ":" + value + ";");
        }
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }

    private void audit(
            AuditEvent.AuditCategory category,
            String toolName,
            SecurityExecutionContext security,
            String fingerprint,
            String summary) {
        auditLog.record(
                AuditEvent.create(
                        category,
                        toolName,
                        security.subject(),
                        security.tenant(),
                        fingerprint,
                        summary));
    }
}
