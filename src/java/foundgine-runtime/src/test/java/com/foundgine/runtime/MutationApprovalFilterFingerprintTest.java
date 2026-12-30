package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.mutation.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.*;
import com.foundgine.runtime.authorization.AllowAllSemanticAuthorizationPolicy;
import com.foundgine.runtime.capabilities.SemanticCapabilityContractDiscovery;
import com.foundgine.runtime.security.warrants.*;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** An approval must not carry over to a filter that combines the same conditions differently. */
class MutationApprovalFilterFingerprintTest {
    private static final EntityId CUSTOMER = EntityId.create("Customer");
    private static final FieldId ID = FieldId.create("Customer", "Id");
    private static final FieldId NAME = FieldId.create("Customer", "Name");

    /** Stub batch provider that, like a real one, certifies the invariants it owns (the engine names it by class name). */
    static final class StubProvider implements IMutationBatchExecutionProvider, IMutationSecurityConformanceEvaluator {
        private final AtomicInteger batches;
        StubProvider(AtomicInteger batches) { this.batches = batches; }
        @Override public MutationBatchResult executeBatch(ExecutionMutationIR ir, ExecutionContext context) {
            batches.incrementAndGet();
            return new MutationBatchResult(List.of(new MutationResult(1)));
        }
        @Override public MutationSecurityConformanceResult evaluate(ExecutionMutationIR ir) {
            return new MutationSecurityConformanceResult(getClass().getName(), ir.requiredSecurityInvariants(), List.of());
        }
    }

    @Test
    void anApprovalForAndDoesNotExecuteOr() throws Exception {
        var model = new SemanticModelBuilder()
                .entity(CUSTOMER, "Customer", e -> e.identity(ID, "Id").field(NAME, "Name", String.class))
                .build();
            var columns = new LinkedHashMap<FieldId, ColumnId>();
            columns.put(ID, new ColumnId(1));
            columns.put(NAME, new ColumnId(2));
            var entitySchema = new MutationEntitySchema(
                    CUSTOMER, "Customer", new LinkedHashSet<>(columns.values()), columns, new ColumnId(1));
            MutationSchema schema = new MutationSchema() {
                @Override public MutationEntitySchema getEntity(EntityId id) {
                    if (CUSTOMER.equals(id)) return entitySchema;
                    throw new NoSuchElementException();
                }
                @Override public MutationRelationshipSchema getRelationship(RelationshipId id) {
                    throw new NoSuchElementException();
                }
            };
        var batches = new AtomicInteger();
        var policy = new AllowAllSemanticAuthorizationPolicy();
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var key = generator.generateKeyPair();
        ISecurityWarrantKeyResolver resolver = keyId -> (RSAPublicKey) key.getPublic();
        var engine = new FoundgineMutationEngine(schema, policy, new StubProvider(batches), model, resolver,
                "issuer", new MemorySecurityWarrantReplayStore(), null,
                new MemorySecurityWarrantRevocationStore(), null);
        var grants = SemanticCapabilityContractDiscovery.describe(model, policy).capabilities().stream()
                .map(c -> new CapabilityGrant(c.id(), c.operation(), List.of()))
                .toList();
        var now = Instant.now();
        var warrant = SecurityWarrantSigner.sign(
                new SecurityWarrant("w-1", "issuer", "alice", "api", grants,
                        new SecurityWarrantConstraints(List.of("tenant-a"), null, null, null, null, null),
                        now.minusSeconds(60), now.plusSeconds(600), "nonce-1", "key-1", null, new byte[0], null,
                        List.of()),
                key.getPrivate());
        var context = new SecurityExecutionContext(warrant, "alice", "api", "tenant-a", "tenant-a");
        List<SemanticFilterExpression> parts = List.of(
                new SemanticFieldFilter(ID, SemanticFilterOperator.EQ, 1),
                new SemanticFieldFilter(NAME, SemanticFilterOperator.EQ, "Ada"));

        var approval = engine.approve(update(new SemanticAndFilter(parts), context), "bob");
        var swapped = new MutationPlanApproval(update(new SemanticOrFilter(parts), context),
                approval.approvalId(), approval.planFingerprint(), approval.approvedBy(), approval.approvedAt());

        var failure = assertThrows(IllegalStateException.class,
                () -> engine.executeApprovedAsync(swapped, null, CancellationToken.NONE));
        assertTrue(failure.getMessage().contains("changed after approval"), failure.getMessage());
        assertEquals(0, batches.get());
    }

    private static SemanticMutationRequest update(
            SemanticFilterExpression filter, SecurityExecutionContext context) {
        return new SemanticMutationRequest(
                new SemanticMutationOperationGraph(List.of(new SemanticMutationOperation(
                        CUSTOMER, SemanticMutationKind.UPDATE,
                        List.of(new SemanticMutationField(NAME, "Grace")), filter,
                        List.of(), List.of(), List.of(), List.of()))),
                context);
    }
}
