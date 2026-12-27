package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.CapabilityGrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrantConstraints;
import com.foundgine.runtime.controlplane.ToolCallGovernor;
import com.foundgine.runtime.controlplane.approvals.ApprovalRequest;
import com.foundgine.runtime.controlplane.approvals.InMemoryApprovalStore;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.runtime.controlplane.policygateway.DefaultPolicyGateway;
import com.foundgine.runtime.controlplane.policygateway.IPolicyRule;
import com.foundgine.runtime.controlplane.policygateway.PolicyDecision;
import com.foundgine.runtime.controlplane.riskscoring.CompositeRiskScorer;
import com.foundgine.runtime.controlplane.toolregistry.InMemoryToolRegistry;
import com.foundgine.runtime.controlplane.toolregistry.ToolDescriptor;
import com.foundgine.runtime.routing.DefaultRoutingEngine;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ToolGovernanceApprovalAttackTest {
    private static final PolicyDecision.PolicyOutcome ALLOW = PolicyDecision.PolicyOutcome.ALLOW;
    private static final PolicyDecision.PolicyOutcome DENY = PolicyDecision.PolicyOutcome.DENY;

    private final InMemoryApprovalStore approvals = new InMemoryApprovalStore();
    private final InMemoryToolRegistry registry = new InMemoryToolRegistry();
    private final AtomicReference<PolicyDecision> policy =
            new AtomicReference<>(PolicyDecision.requireApproval("p", "needs a human"));
    private final ToolCallGovernor governor;

    ToolGovernanceApprovalAttackTest() {
        register("orders.cancel", ToolDescriptor.ToolStatus.ACTIVE);
        register("payments.refund", ToolDescriptor.ToolStatus.ACTIVE);
        IPolicyRule rule = (tool, security, risk) -> java.util.Optional.of(policy.get());
        governor = new ToolCallGovernor(registry, new CompositeRiskScorer(), new DefaultPolicyGateway(List.of(rule)),
                approvals, new DefaultRoutingEngine(), new InMemoryAuditLog());
    }

    private void register(String name, ToolDescriptor.ToolStatus status) {
        registry.register(new ToolDescriptor(
                name, List.of(), com.foundgine.runtime.controlplane.riskscoring.RiskScore.RiskTier.HIGH, status));
    }

    private static SecurityExecutionContext caller(String subject, String tenant) {
        var now = Instant.now();
        var warrant = new SecurityWarrant("w", "issuer", subject, "api", List.<CapabilityGrant>of(),
                new SecurityWarrantConstraints(List.of(tenant), null, null, null, null, null),
                now.minusSeconds(60), now.plusSeconds(600), "nonce", "key", null, new byte[0], null, List.of());
        return new SecurityExecutionContext(warrant, subject, "api", tenant, tenant);
    }

    private String openAndGrant(SecurityExecutionContext who, String... approvers) {
        var id = governor.govern("orders.cancel", who).pendingApproval().approvalId();
        for (var approver : approvers) {
            approvals.recordDecision(id, new ApprovalRequest.ApprovalGrant(approver, true, null, Instant.now()));
        }
        return id;
    }

    private PolicyDecision.PolicyOutcome resume(String tool, SecurityExecutionContext who, String id) {
        return governor.resumeAfterApproval(tool, who, id).outcome();
    }

    @Test
    void anApprovalWorksOnce() {
        var alice = caller("alice", "t1");
        var id = openAndGrant(alice, "boss");
        assertEquals(ALLOW, resume("orders.cancel", alice, id));
        assertEquals(DENY, resume("orders.cancel", alice, id));
    }

    @Test
    void anApprovalCannotBeMovedToAnotherToolCallerOrTenant() {
        var alice = caller("alice", "t1");
        var id = openAndGrant(alice, "boss");
        assertEquals(DENY, resume("payments.refund", alice, id));
        assertEquals(DENY, resume("orders.cancel", caller("mallory", "t1"), id));
        assertEquals(DENY, resume("orders.cancel", caller("alice", "t2"), id));
        // none of those refusals spent it
        assertEquals(ALLOW, resume("orders.cancel", alice, id));
    }

    @Test
    void callersCannotApproveThemselves() {
        var alice = caller("alice", "t1");
        assertEquals(DENY, resume("orders.cancel", alice, openAndGrant(alice, "alice")));
    }

    @Test
    void oneApproverCannotCountTwice() {
        var request = ApprovalRequest.create("a", "f", 2)
                .withGrant(new ApprovalRequest.ApprovalGrant("boss", true, null, Instant.now()))
                .withGrant(new ApprovalRequest.ApprovalGrant("boss", true, null, Instant.now()));
        assertEquals(ApprovalRequest.ApprovalStatus.PENDING, request.status());
    }

    @Test
    void policyAndToolStatusAreCheckedAgainOnResume() {
        var alice = caller("alice", "t1");
        var id = openAndGrant(alice, "boss");
        policy.set(PolicyDecision.deny("p", "changed"));
        assertEquals(DENY, resume("orders.cancel", alice, id));
        policy.set(PolicyDecision.allow("p", "ok"));
        register("orders.cancel", ToolDescriptor.ToolStatus.DISABLED);
        assertEquals(DENY, resume("orders.cancel", alice, id));
    }
}
