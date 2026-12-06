package com.foundgine.providers.storage.sql.mutation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.foundgine.core.execution.ExecutionContext;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SqlMutationExecutionProviderTest {
    @Test
    void generic_sql_provider_rejects_version_fence_before_execution() {
        var context = new ExecutionContext(Map.of(
                ExecutionContext.VERSION_FENCE_VERSION, "v2",
                ExecutionContext.VERSION_FENCE_EPOCH, 7L));

        var connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                java.sql.Connection.class.getClassLoader(),
                new Class<?>[] { java.sql.Connection.class },
                (proxy, method, args) -> null);
        var error = assertThrows(IllegalStateException.class,
                () -> new SqlMutationExecutionProvider(connection).execute(null, context));

        org.junit.jupiter.api.Assertions.assertTrue(
                error.getMessage().contains("Version-fenced mutations are not supported"));
    }

    @Test
    void jdbcNormalizesFoundgineNamedParametersToPositionalPlaceholders() {
        assertEquals(
                "UPDATE \"orders\" SET \"quantity\" = ? WHERE \"id\" = ? AND \"tenant_id\" = ?",
                SqlMutationExecutionProvider.toJdbcSql(
                        "UPDATE \"orders\" SET \"quantity\" = @p0 WHERE \"id\" = @p1 AND"
                                + " \"tenant_id\" = @p12"));
    }

    @Test
    void jdbcLeavesAtSignsThatAreNotFoundgineParametersUntouched() {
        assertEquals(
                "SELECT '@p', email FROM users WHERE email LIKE '%@example.com'",
                SqlMutationExecutionProvider.toJdbcSql(
                        "SELECT '@p', email FROM users WHERE email LIKE '%@example.com'"));
    }
}
