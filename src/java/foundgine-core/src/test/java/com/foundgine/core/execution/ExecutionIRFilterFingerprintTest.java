package com.foundgine.core.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.query.*;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

/** Mirrors FilterFingerprintTests.cs: the Execution IR fingerprint covers filter contents. */
class ExecutionIRFilterFingerprintTest {
    @Test
    void everyDifferentFilterHasADifferentFingerprint() {
        var eq = new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.EQ, 1);
        var other = new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.EQ, 2);
        List<SemanticFilterExpression> filters =
                List.of(
                        eq,
                        other,
                        new SemanticFieldFilter(new FieldId(2), SemanticFilterOperator.EQ, 1),
                        new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.NEQ, 1),
                        new SemanticAndFilter(List.of(eq, other)),
                        new SemanticOrFilter(List.of(eq, other)));

        assertEquals(
                filters.size(),
                filters.stream().map(ExecutionIRFilterFingerprintTest::of).distinct().count());
    }

    private static String of(SemanticFilterExpression filter) {
        var options = new SemanticQueryOptions(filter, null, null, null, null, null);
        var root =
                new ExecutionIRNode(
                        1, ExecutionOperation.SCAN, new EntityId(1), List.of(new FieldId(1)),
                        null, null, List.of(), options, null, null);
        return ExecutionIRFingerprint.create(
                new ExecutionIR(
                        root,
                        List.of(),
                        new SemanticPlanAuthorizationBinding("contract", "authorization")));
    }
}
