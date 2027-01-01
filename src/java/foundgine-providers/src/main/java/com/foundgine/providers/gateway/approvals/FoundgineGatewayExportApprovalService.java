package com.foundgine.providers.gateway.approvals;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationException;
import com.foundgine.core.semantic.security.execution.ISecurityExecutionContextProvider;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContextProviderExtensions;
import com.foundgine.providers.gateway.FoundgineGatewayEventType;
import com.foundgine.providers.gateway.IFoundgineGatewayEventPublisher;
import com.foundgine.providers.gateway.diagnostics.FoundgineGatewayDiagnostics;
import com.foundgine.runtime.IFoundgineExportExecutor;
import com.foundgine.runtime.PlanApproval;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/**
 * Export approval boundary: one subject requests, a different eligible subject in the same tenant approves, and only
 * the requester executes, once, under the requester's own current authority. The approver's authority never widens
 * what is exported.
 */
public final class FoundgineGatewayExportApprovalService {
    private static final String SUBJECT = "semantic.export";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IFoundgineExportExecutor executor;
    private final IFoundgineGatewayExportApprovalStore store;
    private final ISecurityExecutionContextProvider security;
    private final IFoundgineGatewayEventPublisher events;
    private final FoundgineGatewayExportApprovalOptions options;
    private final Clock clock;

    public FoundgineGatewayExportApprovalService(IFoundgineExportExecutor executor,
            IFoundgineGatewayExportApprovalStore store, ISecurityExecutionContextProvider security,
            IFoundgineGatewayEventPublisher events, FoundgineGatewayExportApprovalOptions options, Clock clock) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.store = Objects.requireNonNull(store, "store");
        this.security = Objects.requireNonNull(security, "security");
        this.events = Objects.requireNonNull(events, "events");
        this.options = Objects.requireNonNull(options, "options");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** Authorizes the export and records it as pending. No data is read. */
    public FoundgineGatewayExportReceipt request(SemanticRequest request) {
        Objects.requireNonNull(request, "request");
        var caller = caller("export request");
        var exportId = newId();
        Instant now = clock.instant();
        Instant expires = now.plus(options.lifetime());

        PlanApproval plan;
        try {
            // Security supplied in the request is never trusted; the host context replaces it.
            plan = executor.approveExportPlan(withSecurity(request, caller), caller.subject());
        } catch (RuntimeException failure) {
            store.appendEvidence(new FoundgineGatewayApprovalEvidence(newId(), "ExportRequestRefused",
                    caller.subject(), caller.tenant(), "", now, now, exportId, caller.subject()));
            throw failure;
        }

        var raw = new byte[32];
        RANDOM.nextBytes(raw);
        var handle = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        var record = new FoundgineGatewayExportApproval(digest(handle), exportId,
                withRequest(plan, withSecurity(plan.request(), null), plan.approvedBy(), plan.approvedAt()),
                caller.subject(), caller.tenant(), expires, FoundgineGatewayExportState.PENDING, null, null, 0);
        store.create(record, evidence("ExportRequested", record, caller));
        return new FoundgineGatewayExportReceipt(handle, exportId, expires, plan.planFingerprint());
    }

    /** Returns the pending request to an eligible, independent approver; empty otherwise. */
    public Optional<FoundgineGatewayExportReview> review(String handle) {
        var caller = approver("export review");
        return findDecidable(handle, caller).map(r -> new FoundgineGatewayExportReview(r.exportId(),
                r.plan().request(), r.requestedBy(), r.expiresAt(), r.plan().planFingerprint()));
    }

    /** Approves the exact plan the approver reviewed. */
    public boolean approve(String handle, String planFingerprint) {
        var caller = approver("export approval");
        var found = findDecidable(handle, caller);
        if (found.isEmpty() || !found.get().plan().planFingerprint().equals(planFingerprint)) return false;
        var record = found.get();
        var next = record.approved(caller.subject(), clock.instant());
        return store.tryUpdate(record.version(), next, evidence("ExportApproved", next, caller));
    }

    /** Refuses a pending export. Final. */
    public boolean reject(String handle) {
        var caller = approver("export rejection");
        var found = findDecidable(handle, caller);
        if (found.isEmpty()) return false;
        var next = found.get().next(FoundgineGatewayExportState.REJECTED);
        return store.tryUpdate(found.get().version(), next, evidence("ExportRejected", next, caller));
    }

    /** The requester or any eligible approver in the tenant may revoke an export that has not run. */
    public boolean revoke(String handle) {
        var caller = caller("export revocation");
        var found = find(handle, caller);
        if (found.isEmpty()) return false;
        var record = found.get();
        boolean open = record.state() == FoundgineGatewayExportState.PENDING
                || record.state() == FoundgineGatewayExportState.APPROVED;
        if (!open || (!record.requestedBy().equals(caller.subject()) && !options.isApprover().test(caller)))
            return false;
        var next = record.next(FoundgineGatewayExportState.REVOKED);
        return store.tryUpdate(record.version(), next, evidence("ExportRevoked", next, caller));
    }

    /**
     * Executes an approved export for its requester; empty when the handle is not executable by this caller.
     * <b>At-most-once:</b> the approval is consumed before execution, so a failure needs a new request. Rows are
     * returned only after completion evidence has been stored.
     */
    public CompletionStage<Optional<ExecutionResult>> executeAsync(
            String handle, ExecutionContext context, CancellationToken cancellationToken) {
        SecurityExecutionContext caller;
        FoundgineGatewayExportApproval consumed;
        try {
            caller = caller("export execution");
            var found = find(handle, caller);
            if (found.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
            var record = found.get();
            if (record.state() != FoundgineGatewayExportState.APPROVED || record.approvedBy() == null
                    || !record.requestedBy().equals(caller.subject())
                    || record.approvedBy().equals(caller.subject())
                    || !record.expiresAt().isAfter(clock.instant()))
                return CompletableFuture.completedFuture(Optional.empty());

            var stillEligible = options.isApproverStillEligible();
            if (stillEligible != null && !stillEligible.test(record.approvedBy(), record.tenant())) {
                store.appendEvidence(evidence("ExportExecutionRefused", record, caller));
                throw new SecurityException("The export approver is no longer eligible.");
            }

            consumed = record.next(FoundgineGatewayExportState.CONSUMED);
            if (!store.tryUpdate(record.version(), consumed, evidence("ExportConsumed", consumed, caller)))
                return CompletableFuture.completedFuture(Optional.empty()); // revoked or already taken
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }

        var correlationId = consumed.exportId();
        CompletionStage<ExecutionResult> running;
        try {
            events.publish(FoundgineGatewayEventType.EXECUTION_STARTED, SUBJECT, correlationId, null, Map.of());
            var plan = withRequest(consumed.plan(), withSecurity(consumed.plan().request(), caller),
                    consumed.approvedBy(), consumed.approvedAt());
            running = executor.executeApprovedExportAsync(plan, context, cancellationToken);
        } catch (RuntimeException failure) {
            running = CompletableFuture.failedFuture(failure);
        }

        return running.handle((result, error) -> {
            if (error != null) {
                var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                store.appendEvidence(evidence("ExportFailed", consumed, caller));
                notifyOutcome(cause instanceof SecurityException || cause instanceof SemanticAuthorizationException
                        ? FoundgineGatewayEventType.AUTHORIZATION_DENIED
                        : FoundgineGatewayEventType.EXECUTION_FAILED, correlationId);
                throw new CompletionException(cause);
            }
            store.appendEvidence(evidence("ExportCompleted", consumed, caller));
            notifyOutcome(FoundgineGatewayEventType.EXECUTION_COMPLETED, correlationId);
            return Optional.of(result);
        });
    }

    private void notifyOutcome(FoundgineGatewayEventType type, String correlationId) {
        try {
            events.publish(type, SUBJECT, correlationId, null, Map.of());
        } catch (RuntimeException failure) {
            FoundgineGatewayDiagnostics.recordHookFailure("export-notification", false);
        }
    }

    private Optional<FoundgineGatewayExportApproval> find(String handle, SecurityExecutionContext caller) {
        validateHandle(handle);
        return store.find(digest(handle)).filter(r -> Objects.equals(r.tenant(), caller.tenant()));
    }

    /** A pending, unexpired request that this caller did not make. */
    private Optional<FoundgineGatewayExportApproval> findDecidable(String handle, SecurityExecutionContext caller) {
        return find(handle, caller).filter(r -> r.state() == FoundgineGatewayExportState.PENDING
                && !r.requestedBy().equals(caller.subject()) && r.expiresAt().isAfter(clock.instant()));
    }

    private SecurityExecutionContext caller(String operation) {
        return SecurityExecutionContextProviderExtensions.requireSecurityExecutionContext(
                security, "Gateway", operation);
    }

    private SecurityExecutionContext approver(String operation) {
        var caller = caller(operation);
        if (!options.isApprover().test(caller))
            throw new SecurityException("The caller is not an eligible export approver.");
        return caller;
    }

    private FoundgineGatewayApprovalEvidence evidence(
            String type, FoundgineGatewayExportApproval record, SecurityExecutionContext actor) {
        return new FoundgineGatewayApprovalEvidence(newId(), type, actor.subject(), record.tenant(),
                record.plan().planFingerprint(), clock.instant(), record.expiresAt(), record.exportId(),
                record.requestedBy());
    }

    private static SemanticRequest withSecurity(SemanticRequest request, SecurityExecutionContext security) {
        return new SemanticRequest(request.root(), request.selections(), request.options(), security);
    }

    private static PlanApproval withRequest(
            PlanApproval plan, SemanticRequest request, String approvedBy, Instant approvedAt) {
        return new PlanApproval(request, plan.approvalId(), plan.planFingerprint(), plan.semanticModelVersion(),
                plan.capabilityContractVersion(), plan.capabilityVersion(), plan.intentVersion(), plan.planVersion(),
                approvedBy, approvedAt);
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static void validateHandle(String handle) {
        if (handle == null || !handle.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Export approval handle is invalid.");
    }

    private static String digest(String handle) {
        try {
            return HexFormat.of().withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(handle.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
