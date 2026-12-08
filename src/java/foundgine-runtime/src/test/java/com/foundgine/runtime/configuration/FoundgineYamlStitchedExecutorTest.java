package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.*;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.*;
import com.foundgine.runtime.IFoundgineExecutor;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

/** Segment-level tests of the stitched executor with fake per-segment engines. */
class FoundgineYamlStitchedExecutorTest {
    private static final UUID ADA = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static SecurityWarrant warrant(String id) {
        return SecurityWarrant.ofDefaults(id, "iss", "sub", "aud", List.of(), SecurityWarrantConstraints.UNRESTRICTED,
                Instant.now(), Instant.now().plusSeconds(60), id + "-nonce", "k", null, new byte[0]);
    }
    private static SemanticRequest request(String entity, String warrantId) {
        SecurityExecutionContext sec = warrantId == null ? null
                : new SecurityExecutionContext(warrant(warrantId), "sub", "aud");
        return new SemanticRequest(EntityId.create(entity), List.of(), null, sec);
    }
    private static IFoundgineExecutor fake(List<Map<String, Object>> rows, List<SemanticRequest> seen) {
        return new IFoundgineExecutor() {
            public CompletionStage<ExecutionResult> executeAsync(SemanticRequest r, ExecutionContext c, CancellationToken t) {
                seen.add(r);
                List<ExecutionRow> out = new ArrayList<>();
                for (Map<String, Object> row : rows) out.add(new ExecutionRow(row));
                return CompletableFuture.completedFuture(new ExecutionResult(out));
            }
            public CompletionStage<ExecutionResult> executeAsync(ReadIntent i, ExecutionContext c, CancellationToken t) {
                throw new UnsupportedOperationException();
            }
        };
    }
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }


    private static IntegrationMetadata integration() {
        var customer = new ModelContractMetadata("Customer", "v1",
                List.of(new PropertyMetadata("Id", "uuid", false), new PropertyMetadata("Name", "string", false)),
                List.of(new RelationshipMetadata("Orders", "Order", true, "Id", "CustomerId")), List.of(), false, List.of());
        var order = new ModelContractMetadata("Order", "v1",
                List.of(new PropertyMetadata("Id", "int32", false), new PropertyMetadata("CustomerId", "uuid", false),
                        new PropertyMetadata("Total", "decimal", false)), List.of(), List.of(), false, List.of());
        return new IntegrationMetadata("D", "v1", "fp", List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(customer, order), List.of());
    }

    private static final List<Map<String, Object>> PARENTS = List.of(
            row("Id", ADA.toString(), "Name", "Ada"), row("Id", BOB.toString(), "Name", "Bob"));
    private static final List<Map<String, Object>> CHILDREN = List.of(
            row("Id", 1, "CustomerId", ADA.toString(), "Total", "10.50"),
            row("Id", 2, "CustomerId", ADA.toString(), "Total", 4));

    private static FoundgineYamlStitchedExecutor executor(List<Map<String, Object>> parents, List<SemanticRequest> parentSeen,
            List<SemanticRequest> childSeen) {
        var integration = integration();
        return new FoundgineYamlStitchedExecutor(integration, new FoundgineYamlMappingProjector(integration, id -> null),
                fake(parents, parentSeen), fake(CHILDREN, childSeen));
    }

    @Test
    @SuppressWarnings("unchecked")
    void stitchesChildrenUnderOwnWarrantAndPassesProjectedKeys() throws Exception {
        var parentSeen = new ArrayList<SemanticRequest>();
        var childSeen = new ArrayList<SemanticRequest>();
        Set<Object>[] keys = new Set[1];
        var result = executor(PARENTS, parentSeen, childSeen).executeAsync("Customer", "v1", "Orders",
                request("Customer", "w-root"), k -> { keys[0] = k; return request("Order", "w-child"); }, null, null)
                .toCompletableFuture().get();
        assertEquals(Set.of(ADA, BOB), keys[0]);
        assertEquals(2, ((List<Object>) result.get(0).get("Orders")).size());
        assertTrue(((List<Object>) result.get(1).get("Orders")).isEmpty());
        assertEquals("w-root", parentSeen.get(0).security().warrant().id());
        assertEquals("w-child", childSeen.get(0).security().warrant().id());
    }

    @Test
    void childSegmentMustCarryItsOwnDistinctWarrant() {
        var shared = new SecurityExecutionContext(warrant("w-shared"), "sub", "aud");
        var parent = new SemanticRequest(EntityId.create("Customer"), List.of(), null, shared);
        var executor = executor(PARENTS, new ArrayList<>(), new ArrayList<>());
        var reuse = assertThrows(ExecutionException.class, () -> executor.executeAsync("Customer", "v1", "Orders", parent,
                k -> new SemanticRequest(EntityId.create("Order"), List.of(), null, shared), null, null).toCompletableFuture().get());
        assertInstanceOf(SecurityException.class, reuse.getCause());
        var sameIdentity = assertThrows(ExecutionException.class, () -> executor.executeAsync("Customer", "v1", "Orders",
                request("Customer", "w-same-id"), k -> request("Order", "w-same-id"), null, null)
                .toCompletableFuture().get());
        assertInstanceOf(SecurityException.class, sameIdentity.getCause());
        var missing = assertThrows(ExecutionException.class, () -> executor.executeAsync("Customer", "v1", "Orders",
                request("Customer", "w1"), k -> request("Order", null), null, null).toCompletableFuture().get());
        assertInstanceOf(SecurityException.class, missing.getCause());
    }

    @Test
    void childSegmentIsNotExecutedWhenParentHasNoJoinKeys() throws Exception {
        var childSeen = new ArrayList<SemanticRequest>();
        var result = executor(List.of(), new ArrayList<>(), childSeen).executeAsync("Customer", "v1", "Orders",
                request("Customer", "w1"), k -> { throw new AssertionError("factory must not run"); }, null, null)
                .toCompletableFuture().get();
        assertTrue(result.isEmpty());
        assertTrue(childSeen.isEmpty());
    }

    @Test
    void parentSegmentMustCarryItsOwnWarrantBeforeExecution() {
        var parentSeen = new ArrayList<SemanticRequest>();
        var executor = executor(PARENTS, parentSeen, new ArrayList<>());
        assertThrows(SecurityException.class, () -> executor.executeAsync("Customer", "v1", "Orders",
                request("Customer", null), k -> request("Order", "w-child"), null, null));
        assertTrue(parentSeen.isEmpty());
    }

    @Test
    void joinKeyLimitFailsClosedBeforeChildExecution() {
        var integration = integration();
        var parentSeen = new ArrayList<SemanticRequest>();
        var childSeen = new ArrayList<SemanticRequest>();
        var bounded = new FoundgineYamlStitchedExecutor(integration,
                new FoundgineYamlMappingProjector(integration, id -> null),
                fake(PARENTS, parentSeen), fake(CHILDREN, childSeen), 1);
        var error = assertThrows(ExecutionException.class, () -> bounded.executeAsync("Customer", "v1", "Orders",
                request("Customer", "w-root"), k -> request("Order", "w-child"), null, null)
                .toCompletableFuture().get());
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertTrue(childSeen.isEmpty());
    }

    @Test
    void joinKeyLimitMustBePositive() {
        var integration = integration();
        assertThrows(IllegalArgumentException.class, () -> new FoundgineYamlStitchedExecutor(integration,
                new FoundgineYamlMappingProjector(integration, id -> null),
                fake(PARENTS, new ArrayList<>()), fake(CHILDREN, new ArrayList<>()), 0));
    }

    @Test
    void unknownRelationshipFailsBeforeExecution() {
        assertThrows(IllegalArgumentException.class, () -> executor(PARENTS, new ArrayList<>(), new ArrayList<>())
                .executeAsync("Customer", "v1", "Nope", request("Customer", "w1"), k -> null, null, null));
    }
}
