package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;
import com.foundgine.providers.storage.sql.security.SqlSecurityConformance;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Runs the forged-plan cases shared with C# (src/conformance/sql-forged-plan-vectors.json). */
class SqlForgedPlanConformanceTest {
    private static final EntityId CUSTOMER = EntityId.create("Customer");
    private static final FieldId ID = FieldId.create("Customer", "Id");
    private static final FieldId TENANT = FieldId.create("Customer", "TenantId");

    private final ExecutionIR ir = ir();
    private final SqlPlan compiled = compile(ir);

    @Test
    void onlyTheCompilersOwnUnchangedPlanIsAccepted() throws Exception {
        JsonNode cases = new ObjectMapper()
                .readTree(Files.readString(Path.of("../../conformance/sql-forged-plan-vectors.json")))
                .get("cases");
        assertFalse(cases.isEmpty());
        for (JsonNode item : cases) {
            String name = item.get("name").asText();
            String expected = item.get("expected").asText();
            SqlPlan plan = apply(item.get("change").asText());
            var violations = SqlSecurityConformance.verify(ir, plan).violations();

            if (expected.equals("accepted")) {
                assertTrue(plan.originViolation().isEmpty(), name);
                assertTrue(violations.isEmpty(), name);
                plan.ensureCompilerProduced();
                continue;
            }

            var refused = assertThrows(IllegalStateException.class, plan::ensureCompilerProduced, name);
            assertTrue(refused.getMessage().startsWith(expected + ":"), name);
            assertTrue(violations.stream().anyMatch(x -> x.startsWith(expected + ":")), name);
        }
    }

    @Test
    void theExecutorRefusesAHandBuiltPlanWithoutTouchingTheConnection() {
        var touched = new ArrayList<String>();
        var connection = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    touched.add(method.getName());
                    throw new AssertionError("The connection was used: " + method.getName());
                });
        var forged = rebuild("SELECT * FROM \"Customer\"", compiled.parameters(), compiled.authorization());

        var result = new SqlExecutionProvider(connection)
                .executeAsync(forged, new ExecutionContext(Map.of()), CancellationToken.NONE)
                .toCompletableFuture();
        var failure = assertThrows(Exception.class, result::join);

        assertTrue(failure.getCause().getMessage().startsWith(SqlPlan.NOT_COMPILED + ":"));
        assertTrue(touched.isEmpty());
    }

    private SqlPlan apply(String change) {
        return switch (change) {
            case "none" -> compiled;
            case "rebuild" -> rebuild(compiled.commandText(), compiled.parameters(), compiled.authorization());
            case "command-text" ->
                    rebuild("SELECT * FROM \"Customer\"", compiled.parameters(), compiled.authorization());
            case "drop-authorization" -> rebuild(compiled.commandText(), compiled.parameters(), List.of());
            case "add-parameter" -> {
                var parameters = new ArrayList<>(compiled.parameters());
                parameters.add(new SqlParameterBinding("extra", 1));
                yield rebuild(compiled.commandText(), parameters, compiled.authorization());
            }
            case "mutate-collection-value" -> {
                int[] ids = {1, 2};
                var plan = new SqlPlan(compiled.commandText(), compiled.columns(),
                        List.of(new SqlParameterBinding("ids", ids)), null, null).markCompiled();
                assertTrue(plan.originViolation().isEmpty());
                ids[1] = 3;
                yield plan;
            }
            default -> throw new IllegalStateException("Unknown change '" + change + "'.");
        };
    }

    /** What a faulty or replaced compiler can do with the public API, including binding provenance. */
    private SqlPlan rebuild(
            String sql, List<SqlParameterBinding> parameters, List<SqlAuthorizationPredicate> authorization) {
        var plan = new SqlPlan(
                sql, compiled.columns(), parameters, compiled.pagination(), authorization, compiled.manifest());
        ExecutionIRBoundary.bindProviderPlan(ir, plan);
        return plan;
    }

    private static ExecutionIR ir() {
        var rule =
                AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.contextParameter("context"), "TenantId"));
        var root =
                new ExecutionIRNode(
                        1, ExecutionOperation.SCAN, CUSTOMER, List.of(ID), null, null, List.of(),
                        null, rule, null);
        return new ExecutionIR(
                root,
                List.of(SecurityInvariantIds.PLAN_CACHE_CONTEXT_ISOLATION),
                new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));
    }

    private static SqlPlan compile(ExecutionIR ir) {
        var idColumn = new ColumnId(101);
        var tenantColumn = new ColumnId(102);
        var metadata = new MetadataRegistry();
        metadata.register(
                new EntityMetadata(
                        CUSTOMER,
                        "Customer",
                        List.of(
                                new ColumnMetadata(idColumn, "Id"),
                                new ColumnMetadata(tenantColumn, "TenantId")),
                        "Customer",
                        List.of(
                                new FieldMetadata(
                                        ID, "Id", Long.class,
                                        new ColumnReference(CUSTOMER, idColumn)),
                                new FieldMetadata(
                                        TENANT, "TenantId", Long.class,
                                        new ColumnReference(CUSTOMER, tenantColumn))),
                        new ColumnReference(CUSTOMER, idColumn),
                        null,
                        false,
                        null,
                        null));
        return new SqlCompiler(metadata).compile(ir);
    }
}
