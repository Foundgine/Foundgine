package com.foundgine.providers.storage.sql.security;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.planning.*;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.foundgine.providers.storage.sql.*;
import org.junit.jupiter.api.Test;
import java.util.List;

class SqlManifestConformanceTest {
    @Test
    void sqlProjectionCannotContainFieldsOutsideTheExecutionManifest() {
        var ir = new ExecutionIR(
                new ExecutionIRNode(1, ExecutionOperation.SCAN, new EntityId(1), List.of(new FieldId(1)),
                        null, null, List.of(), null, null, null),
                List.of(SecurityInvariantIds.FIELD_VISIBILITY),
                new SemanticPlanAuthorizationBinding("contract", "authorization"));
        var plan = new SqlPlan("SELECT id, secret FROM customer", List.of(
                new SqlColumnBinding("id", new EntityId(1), new FieldId(1), "id", 1),
                new SqlColumnBinding("secret", new EntityId(1), new FieldId(2), "secret", 1)),
                null, null, null, ExecutionManifest.from(ir));

        var result = SqlSecurityConformance.verify(ir, plan);

        assertFalse(result.isSatisfied());
        assertTrue(result.violations().stream().anyMatch(x -> x.contains("execution.manifest")));
    }
}
