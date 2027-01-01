package com.foundgine.providers.gateway.approvals;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.security.IProviderSecurityConformanceEvaluator;
import com.foundgine.core.execution.security.ProviderSecurityConformanceResult;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.authorization.IExplicitNamedOperationPolicy;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationException;
import com.foundgine.core.semantic.security.SecurityInvariantRegistry;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.*;
import com.foundgine.runtime.*;
import com.foundgine.runtime.security.warrants.*;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Mirrors the C# GatewayExportApprovalTests: engine enforcement and the gateway approval lifecycle together. */
class GatewayExportApprovalTest {
    private static final EntityId CUSTOMER = EntityId.create("Customer");
    private static final EntityId ACCOUNT = EntityId.create("Account");
    private static final FieldId CUSTOMER_ID = FieldId.create("Customer", "Id");
    private static final FieldId CUSTOMER_NAME = FieldId.create("Customer", "Name");
    private static final FieldId ACCOUNT_ID = FieldId.create("Account", "Id");
    private static final FieldId BALANCE = FieldId.create("Account", "Balance");
    private static final RelationshipId ACCOUNTS = RelationshipId.create("Customer", "Accounts");

    @Test
    void independentApprovalLetsTheRequesterExportOnceWithEvidence() {
        var h = new Harness();
        var handle = h.requestAndApprove();

        h.as("alice");
        var result = h.execute(handle);

        assertEquals("bob", result.orElseThrow().receipt().approvedBy());
        assertEquals(1, h.provider.count.get());
        assertTrue(h.execute(handle).isEmpty());
        assertEquals(1, h.provider.count.get());
        assertEquals(List.of("ExportRequested", "ExportApproved", "ExportConsumed", "ExportCompleted"),
                h.store.evidence().stream().map(FoundgineGatewayApprovalEvidence::eventType).toList());
        assertEquals("bob", h.store.evidence().get(1).subject());
        h.store.evidence().forEach(e -> assertEquals("alice", e.requestedBy()));
    }

    @Test
    void readAccessWithoutTheExportCapabilityCannotRequest() {
        var h = new Harness();
        h.policy.exportable.clear();
        h.as("alice");

        assertThrows(SemanticAuthorizationException.class, () -> h.service.request(flat()));
        assertEquals(1, h.store.evidence().size());
        assertEquals("ExportRequestRefused", h.store.evidence().get(0).eventType());
        assertEquals(0, h.provider.count.get());
    }

    @Test
    void nestedEntityWithoutExportRefusesTheWholeRequest() {
        var h = new Harness();
        // The warrant grants Account export, so only the policy refuses: the child must not be silently dropped.
        h.as("alice", "t1", true, "Account");
        var refused = assertThrows(SecurityException.class, () -> h.service.request(nested()));
        assertEquals("Export refused: part of the request is not permitted.", refused.getMessage());

        h.policy.exportable.add(ACCOUNT);
        h.as("alice", "t1", true, "Account");
        assertNotNull(h.service.request(nested()));
    }

    @Test
    void hiddenFieldRefusesTheWholeRequestInsteadOfBeingDropped() {
        var h = new Harness();
        h.policy.hidden.add(CUSTOMER_NAME);
        h.as("alice");
        var request = new SemanticRequest(CUSTOMER,
                List.of(new SemanticSelection(CUSTOMER_ID, null, List.of()),
                        new SemanticSelection(CUSTOMER_NAME, null, List.of())),
                null, null);

        var refused = assertThrows(SecurityException.class, () -> h.service.request(request));
        assertEquals("Export refused: part of the request is not permitted.", refused.getMessage());
    }

    @Test
    void policyWithoutExplicitNamedOperationsCannotExport() {
        var h = new Harness(new CoarsePolicy());
        h.as("alice");
        assertThrows(SecurityException.class, () -> h.service.request(flat()));
    }

    @Test
    void readOnlyWarrantCannotExport() {
        var h = new Harness();
        h.as("alice", "t1", false, null);
        assertThrows(SecurityException.class, () -> h.service.request(flat()));
    }

    @Test
    void onlyAnIndependentEligibleSameTenantSubjectCanApprove() {
        var h = new Harness();
        h.as("alice");
        var receipt = h.service.request(flat());

        h.approvers.add("alice");
        assertFalse(h.service.approve(receipt.handle(), receipt.planFingerprint()));

        h.as("mallory");
        assertThrows(SecurityException.class,
                () -> h.service.approve(receipt.handle(), receipt.planFingerprint()));

        h.as("bob", "t2", true, null);
        assertFalse(h.service.approve(receipt.handle(), receipt.planFingerprint()));

        h.as("bob");
        assertFalse(h.service.approve(receipt.handle(), receipt.planFingerprint() + "x"));
        var review = h.service.review(receipt.handle()).orElseThrow();
        assertEquals("alice", review.requestedBy());
        assertNull(review.request().security());
        assertTrue(h.service.approve(receipt.handle(), receipt.planFingerprint()));
    }

    @Test
    void approverCannotExecuteAndUnapprovedRequestsDoNotRun() {
        var h = new Harness();
        h.as("alice");
        var pending = h.service.request(flat());
        assertTrue(h.execute(pending.handle()).isEmpty());

        var approved = h.requestAndApprove();
        h.as("bob");
        assertTrue(h.execute(approved).isEmpty());
        assertEquals(0, h.provider.count.get());
    }

    @Test
    void revokedRejectedAndExpiredRequestsNeverRun() {
        for (var how : List.of("revoke", "reject", "expire")) {
            var h = new Harness();
            h.as("alice");
            var receipt = h.service.request(flat());
            h.as("bob");
            if (how.equals("reject")) assertTrue(h.service.reject(receipt.handle()));
            else assertTrue(h.service.approve(receipt.handle(), receipt.planFingerprint()));
            if (how.equals("revoke")) assertTrue(h.service.revoke(receipt.handle()));
            if (how.equals("expire")) h.clock.now = h.clock.now.plus(Duration.ofMinutes(11));

            h.as("alice");
            assertTrue(h.execute(receipt.handle()).isEmpty(), how);
            assertEquals(0, h.provider.count.get(), how);
        }
    }

    @Test
    void exportCapabilityWithdrawnAfterApprovalStopsExecutionAndBurnsTheApproval() {
        var h = new Harness();
        var handle = h.requestAndApprove();
        h.policy.exportable.clear();
        h.as("alice");

        var failure = assertThrows(CompletionException.class, () -> h.execute(handle));
        assertInstanceOf(SemanticAuthorizationException.class, failure.getCause());
        assertEquals(0, h.provider.count.get());
        var evidence = h.store.evidence();
        assertEquals("ExportFailed", evidence.get(evidence.size() - 1).eventType());

        h.policy.exportable.add(CUSTOMER);
        h.as("alice");
        assertTrue(h.execute(handle).isEmpty());
    }

    @Test
    void rowRuleThatChangesAfterApprovalStopsExecution() {
        var h = new Harness();
        var handle = h.requestAndApprove();
        h.policy.exportRows = AuthorizationPredicate.constant("closed");
        h.as("alice");

        var failure = assertThrows(CompletionException.class, () -> h.execute(handle));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(0, h.provider.count.get());
    }

    @Test
    void exportRowRuleIsPartOfTheApprovedPlan() {
        var h = new Harness();
        h.as("alice");
        var open = h.service.request(flat());
        h.policy.exportRows = AuthorizationPredicate.constant("closed");
        h.as("alice");
        var narrowed = h.service.request(flat());

        assertNotEquals(open.planFingerprint(), narrowed.planFingerprint());
    }

    @Test
    void approverWhoIsNoLongerEligibleStopsExecution() {
        var h = new Harness();
        var handle = h.requestAndApprove();
        h.approvers.remove("bob");
        h.as("alice");

        var failure = assertThrows(CompletionException.class, () -> h.execute(handle));
        assertInstanceOf(SecurityException.class, failure.getCause());
        assertEquals(0, h.provider.count.get());
    }

    private static SemanticRequest flat() {
        return new SemanticRequest(CUSTOMER,
                List.of(new SemanticSelection(CUSTOMER_NAME, null, List.of())), null, null);
    }

    private static SemanticRequest nested() {
        return new SemanticRequest(CUSTOMER,
                List.of(new SemanticSelection(CUSTOMER_NAME, null, List.of()),
                        new SemanticSelection(null, ACCOUNTS,
                                List.of(new SemanticSelection(BALANCE, null, List.of())))),
                null, null);
    }

    static final class Harness {
        private final KeyPair key = newKey();
        private SecurityExecutionContext caller;
        final Policy policy = new Policy();
        final Set<String> approvers = new HashSet<>(Set.of("bob"));
        final CountingProvider provider = new CountingProvider();
        final InMemoryFoundgineGatewayExportApprovalStore store = new InMemoryFoundgineGatewayExportApprovalStore();
        final ManualClock clock = new ManualClock();
        final FoundgineEngine engine;
        final FoundgineGatewayExportApprovalService service;

        Harness() {
            this(null);
        }

        Harness(ISemanticAuthorizationPolicy override) {
            this(override, null);
        }

        /** {@code shared} replaces the in-memory store, for tests over a durable one. */
        Harness(ISemanticAuthorizationPolicy override, IFoundgineGatewayExportApprovalStore shared) {
            var model = new SemanticModelBuilder()
                    .entity(CUSTOMER, "Customer", e -> e.identity(CUSTOMER_ID, "Id")
                            .field(CUSTOMER_NAME, "Name", String.class)
                            .relationship(ACCOUNTS, "Accounts", ACCOUNT, RelationshipCardinality.MANY))
                    .entity(ACCOUNT, "Account", e -> e.identity(ACCOUNT_ID, "Id")
                            .field(BALANCE, "Balance", Long.class))
                    .build();
            ISecurityWarrantKeyResolver keys = keyId -> (RSAPublicKey) key.getPublic();
            var options = new FoundgineOptions()
                    .model(model)
                    .authorizationPolicy(override != null ? override : policy)
                    .warrantKeyResolver(keys)
                    .expectedWarrantIssuer("issuer")
                    .warrantReplayStore(new MemorySecurityWarrantReplayStore())
                    .warrantRevocationStore(new MemorySecurityWarrantRevocationStore());
            var services = new FoundgineServiceRegistry();
            FoundgineServiceCollectionExtensions.addFoundgine(services, options, new Compiler(), provider);
            var executor = services.getRequiredService(IFoundgineExportExecutor.class);
            engine = services.getRequiredService(FoundgineEngine.class);
            service = new FoundgineGatewayExportApprovalService(
                    executor, shared != null ? shared : store, () -> caller, (type, subject, correlationId, providerId, attributes) -> {},
                    new FoundgineGatewayExportApprovalOptions(
                            c -> approvers.contains(c.subject()),
                            (subject, tenant) -> approvers.contains(subject),
                            null),
                    clock);
        }

        Optional<ExecutionResult> execute(String handle) {
            return service.executeAsync(handle, null, CancellationToken.NONE).toCompletableFuture().join();
        }

        void as(String subject) {
            as(subject, "t1", true, null);
        }

        /** Switches caller and issues a fresh single-use warrant. */
        void as(String subject, String tenant, boolean exportGrant, String extraEntity) {
            var grants = new ArrayList<CapabilityGrant>();
            for (var c : engine.describeCapabilityContract().capabilities())
                if ("read".equals(c.operation())) grants.add(new CapabilityGrant(c.id(), "read"));
            if (exportGrant) {
                grants.add(new CapabilityGrant("Customer.Export", "export"));
                if (extraEntity != null) grants.add(new CapabilityGrant(extraEntity + ".Export", "export"));
            }
            var now = Instant.now();
            var warrant = SecurityWarrantSigner.sign(new SecurityWarrant(
                    UUID.randomUUID().toString(), "issuer", subject, "api", grants,
                    SecurityWarrantConstraints.UNRESTRICTED, now.minusSeconds(60), now.plusSeconds(600),
                    UUID.randomUUID().toString(), "k", null, new byte[0], null, List.of()), key.getPrivate());
            caller = new SecurityExecutionContext(warrant, subject, "api", tenant, null);
        }

        String requestAndApprove() {
            as("alice");
            var receipt = service.request(flat());
            as("bob");
            assertTrue(service.approve(receipt.handle(), receipt.planFingerprint()));
            return receipt.handle();
        }

        private static KeyPair newKey() {
            try {
                var generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                return generator.generateKeyPair();
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private static class CoarsePolicy implements ISemanticAuthorizationPolicy {
        @Override public boolean canAccessEntity(EntityId id) { return true; }
        @Override public boolean canAccessField(EntityId entityId, FieldId fieldId) { return true; }
        @Override public boolean canAccessRelationship(EntityId id, RelationshipId relationship) { return true; }
    }

    private static final class Policy extends CoarsePolicy implements IExplicitNamedOperationPolicy {
        final Set<EntityId> exportable = new HashSet<>(Set.of(CUSTOMER));
        AuthorizationPredicate exportRows;
        final Set<FieldId> hidden = new HashSet<>();

        @Override public boolean canAccessField(EntityId entityId, FieldId fieldId) {
            return !hidden.contains(fieldId);
        }

        @Override public AuthorizationDecision getEntityAccess(
                EntityId id, AuthorizationOperation operation, AuthorizationOperationName name) {
            if (name == null) return AuthorizationDecision.ALLOWED;
            if (!exportable.contains(id)) return AuthorizationDecision.DENIED;
            return exportRows == null
                    ? AuthorizationDecision.ALLOWED
                    : AuthorizationDecision.conditional(exportRows);
        }
    }

    private static final class ManualClock extends Clock {
        Instant now = Instant.now();

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static final class Compiler implements IProviderPlanCompiler, ISecurityInvariantProviderCompiler,
            IProviderSecurityConformanceEvaluator {
        @Override public ProviderPlan compile(ExecutionIR ir) {
            var plan = new Plan();
            ExecutionIRBoundary.bindProviderPlan(ir, plan);
            return plan;
        }

        @Override public Collection<String> preservedSecurityInvariants() {
            return SecurityInvariantRegistry.allInvariants().stream().map(x -> x.id()).toList();
        }

        @Override public ProviderSecurityConformanceResult evaluate(ExecutionIR ir, ProviderPlan plan) {
            var required = ir.requiredSecurityInvariants();
            return new ProviderSecurityConformanceResult(plan.provider(), required, required, List.of());
        }
    }

    private static final class Plan extends ProviderPlan {
        Plan() {
            super("test");
        }
    }

    static final class CountingProvider implements IExecutionProvider {
        final AtomicInteger count = new AtomicInteger();

        @Override public CompletionStage<ExecutionResult> executeAsync(
                ProviderPlan plan, ExecutionContext context, CancellationToken cancellationToken) {
            count.incrementAndGet();
            var evidence = ExecutionEvidenceFactory.create("test", "placeholder", List.of(1), 1, 0, null);
            return CompletableFuture.completedFuture(new ExecutionResult(
                    List.of(new ExecutionRow(Map.of("Name", "Alice"))), null, evidence, null));
        }
    }
}
