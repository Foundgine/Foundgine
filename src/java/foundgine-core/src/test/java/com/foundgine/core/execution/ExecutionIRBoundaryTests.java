package com.foundgine.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlan;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.planning.SemanticPlanNode;
import com.foundgine.core.semantic.query.SemanticQueryOptions;

import org.junit.jupiter.api.Test;

import java.util.List;

class ExecutionIRBoundaryTests {
    @Test
    void executionIrRequiresAuthorizationBinding() {
        var node =
                new SemanticPlanNode(
                        1,
                        ExecutionOperation.SCAN,
                        EntityId.create("Customer"),
                        List.of(),
                        null,
                        null,
                        List.of());
        var plan = new SemanticPlan(node);
        assertThrows(IllegalStateException.class, () -> ExecutionIRCompiler.compile(plan));
    }

    @Test
    void executionIrFingerprintIncludesNestedQueryOptions() {
        var entity = EntityId.create("Customer");
        var plain = new ExecutionIRNode(
                2, ExecutionOperation.TRAVERSE, entity, List.of(), null, null, List.of(),
                new SemanticQueryOptions(null, List.of(), 10, 0, null), null, null);
        var paged = new ExecutionIRNode(
                2, ExecutionOperation.TRAVERSE, entity, List.of(), null, null, List.of(),
                new SemanticQueryOptions(null, List.of(), 20, 0, null), null, null);
        var binding = new SemanticPlanAuthorizationBinding("contract", "authorization");
        var first = new ExecutionIR(plain, List.of(), binding);
        var second = new ExecutionIR(paged, List.of(), binding);

        assertNotEquals(ExecutionIRFingerprint.create(first), ExecutionIRFingerprint.create(second));
    }

    @Test
    void executionIrCopiesPlanTopologyAndSecurityRequirements() {
        var entity = EntityId.create("Customer");
        var node =
                new SemanticPlanNode(
                        1, ExecutionOperation.SCAN, entity, List.of(), null, null, List.of());
        var binding = new SemanticPlanAuthorizationBinding("contract", "authorization");
        var plan =
                new SemanticPlan(
                        node, List.of("authorization.required", "visibility.field"), binding);

        var ir = ExecutionIRCompiler.compile(plan);
        assertEquals(1, ir.root().id());
        assertEquals(entity, ir.root().entityId());
        assertEquals(
                List.of("authorization.required", "visibility.field"),
                ir.requiredSecurityInvariants());
        assertSame(binding, ir.authorizationBinding());
    }
}
