package com.foundgine.providers.gateway.approvals;

import com.foundgine.core.semantic.mutation.SemanticMutationOperationGraph;
import com.foundgine.core.semantic.security.execution.ISecurityExecutionContextProvider;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContextProviderExtensions;
import com.foundgine.providers.gateway.execution.IFoundgineGatewayExecution;
import com.foundgine.runtime.MutationExecutionResult;
import com.foundgine.runtime.MutationPlanApproval;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;

/** Creates, revokes and consumes opaque, one-time approval handles. Only a digest of the handle is stored. */
public final class FoundgineGatewayApprovalService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private final IFoundgineGatewayExecution execution;
    private final IFoundgineGatewayApprovalStore store;
    private final ISecurityExecutionContextProvider security;
    private final Clock clock;
    private final Duration lifetime;
    private final boolean allowSelfApproval;
    private final Predicate<SecurityExecutionContext> isApprover;

    public FoundgineGatewayApprovalService(IFoundgineGatewayExecution execution, IFoundgineGatewayApprovalStore store,
            ISecurityExecutionContextProvider security) {
        this(execution, store, security, Clock.systemUTC(), null);
    }

    public FoundgineGatewayApprovalService(IFoundgineGatewayExecution execution, IFoundgineGatewayApprovalStore store,
            ISecurityExecutionContextProvider security, Clock clock, Duration lifetime) {
        this(execution, store, security, clock, lifetime, false);
    }

    /**
     * @param allowSelfApproval a handle can only be executed by the subject who created it, so pass true when a
     *     human confirms their own change and no model or agent can reach both calls. Not a two-person control.
     */
    public FoundgineGatewayApprovalService(IFoundgineGatewayExecution execution, IFoundgineGatewayApprovalStore store,
            ISecurityExecutionContextProvider security, Clock clock, Duration lifetime, boolean allowSelfApproval) {
        this(execution, store, security, clock, lifetime, allowSelfApproval, null);
    }

    /**
     * Two-person approval: the handle is executed by a DIFFERENT subject in the same tenant for whom
     * {@code isApprover} returns true. Evaluate trusted claims or warrant data only. The mutation runs under the
     * approver's security context, and the receipt's {@code approvedBy} names the creator.
     */
    public FoundgineGatewayApprovalService(IFoundgineGatewayExecution execution, IFoundgineGatewayApprovalStore store,
            ISecurityExecutionContextProvider security, Clock clock, Duration lifetime,
            Predicate<SecurityExecutionContext> isApprover) {
        this(execution, store, security, clock, lifetime, false, Objects.requireNonNull(isApprover, "isApprover"));
    }

    private FoundgineGatewayApprovalService(IFoundgineGatewayExecution execution, IFoundgineGatewayApprovalStore store,
            ISecurityExecutionContextProvider security, Clock clock, Duration lifetime, boolean allowSelfApproval,
            Predicate<SecurityExecutionContext> isApprover) {
        this.allowSelfApproval = allowSelfApproval;
        this.isApprover = isApprover;
        this.execution = Objects.requireNonNull(execution, "execution");
        this.store = Objects.requireNonNull(store, "store");
        this.security = Objects.requireNonNull(security, "security");
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.lifetime = lifetime == null ? Duration.ofMinutes(10) : lifetime;
        if (this.lifetime.isZero() || this.lifetime.isNegative() || this.lifetime.compareTo(Duration.ofHours(24)) > 0)
            throw new IllegalArgumentException("Approval lifetime must be greater than zero and no more than 24 hours.");
    }

    public FoundgineGatewayApprovalReceipt create(SemanticMutationOperationGraph graph) {
        Objects.requireNonNull(graph, "graph");
        var identity = SecurityExecutionContextProviderExtensions.requireSecurityExecutionContext(
                security, "Gateway", "gateway mutation approval");
        if (!allowSelfApproval && isApprover == null)
            throw new SecurityException(
                    "Gateway approval is not configured. Construct the service with an approver predicate for two-person "
                            + "approval, or with allowSelfApproval if a human confirms their own change.");
        if (isApprover != null && !(store instanceof ITwoPersonFoundgineGatewayApprovalStore))
            throw new IllegalStateException("Two-person approval requires an ITwoPersonFoundgineGatewayApprovalStore.");
        var approval = execution.approveMutation(graph);
        var approved = approval.request().security();
        if (approved == null || !Objects.equals(approved.subject(), identity.subject())
                || !Objects.equals(approved.tenant(), identity.tenant()))
            throw new SecurityException("The approval security context changed while the approval was being created.");
        var raw = new byte[32];
        RANDOM.nextBytes(raw);
        var handle = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        var expires = clock.instant().plus(lifetime);
        if (!(store instanceof IAtomicFoundgineGatewayApprovalStore atomicStore))
            throw new IllegalStateException("Gateway approval creation requires an atomic approval-plus-audit/outbox store.");
        var evidence = new FoundgineGatewayApprovalEvidence(java.util.UUID.randomUUID().toString().replace("-", ""),
                "ApprovalRequested", identity.subject(), identity.tenant(), approval.planFingerprint(),
                clock.instant(), expires);
        atomicStore.storeWithEvidence(digest(handle), approval, evidence);
        return new FoundgineGatewayApprovalReceipt(handle, expires, approval.planFingerprint());
    }

    /**
     * Consumes the handle (one-time) and executes. Empty when the handle is unknown, expired, revoked or not redeemable
     * by this caller (under two-person approval, the creator cannot redeem it).
     */
    public CompletionStage<Optional<MutationExecutionResult>> executeAsync(String handle) {
        try {
            validateHandle(handle);
            var identity = SecurityExecutionContextProviderExtensions.requireSecurityExecutionContext(
                    security, "Gateway", "gateway approved mutation execution");
            Optional<MutationPlanApproval> approval;
            if (isApprover == null) {
                approval = store.take(digest(handle), identity.subject(), identity.tenant(), clock.instant());
            } else {
                // Checked before the take, so an ineligible caller cannot use up the handle.
                if (!isApprover.test(identity)) throw new SecurityException("The caller is not an eligible approver.");
                if (!(store instanceof ITwoPersonFoundgineGatewayApprovalStore twoPerson))
                    throw new IllegalStateException(
                            "Two-person approval requires an ITwoPersonFoundgineGatewayApprovalStore.");
                approval = twoPerson.takeByAnother(digest(handle), identity.subject(), identity.tenant(), clock.instant());
            }
            if (approval.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
            // The host setting decides, never the stored payload.
            return execution.executeApprovedMutationAsync(approval.get().withSelfApproval(allowSelfApproval))
                    .thenApply(Optional::of);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    public boolean revoke(String handle) {
        validateHandle(handle);
        var identity = SecurityExecutionContextProviderExtensions.requireSecurityExecutionContext(
                security, "Gateway", "gateway mutation approval revocation");
        return store.revoke(digest(handle), identity.subject(), identity.tenant());
    }

    private static void validateHandle(String handle) {
        if (handle == null || handle.length() != 43 || !handle.chars().allMatch(c ->
                (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_'))
            throw new IllegalArgumentException("Approval handle is invalid.");
    }

    private static String digest(String handle) {
        try { return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(handle.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
