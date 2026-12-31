package com.foundgine.providers.storage.sql.security;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.foundgine.providers.storage.sql.SqlCompiler;
import com.foundgine.providers.storage.sql.SqlPlan;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import org.junit.jupiter.api.Test;

import java.util.List;

/** A reusable SQL plan must carry context paths, never context values. */
class SqlContextIsolationTest {
    private static final EntityId CUSTOMER = EntityId.create("Customer");
    private static final FieldId ID = FieldId.create("Customer", "Id");
    private static final FieldId TENANT = FieldId.create("Customer", "TenantId");

    private final ExecutionIR ir = ir();
    private final SqlPlan plan = compile(ir);

    @Test
    void aCompiledPlanIsAccepted() {
        assertTrue(SqlSecurityConformance.verify(ir, plan).isSatisfied());
    }

    @Test
    void aDroppedContextBindingIsRejected() {
        rejects(with(plan.commandText(), plan.effectiveParameters().stream().skip(1).toList()));
    }

    @Test
    void aLiteralInPlaceOfAPlaceholderIsRejected() {
        var name = plan.effectiveParameters().get(0).name();
        rejects(with(plan.commandText().replace("@" + name, "7"), plan.effectiveParameters()));
    }

    @Test
    void aStoredContextValueIsRejectedEvenWhenTheSqlDoesNotShowIt() {
        rejects(
                with(
                        plan.commandText(),
                        plan.effectiveParameters().stream()
                                .map(
                                        x ->
                                                new SqlParameterBinding(
                                                        x.name(), 7, null, x.contextPath(), null))
                                .toList()));
    }

    private SqlPlan with(String sql, List<SqlParameterBinding> parameters) {
        return new SqlPlan(
                sql, plan.columns(), parameters, plan.pagination(), plan.authorization(), plan.manifest());
    }

    private void rejects(SqlPlan changed) {
        assertTrue(
                SqlSecurityConformance.verify(ir, changed).violations().stream()
                        .anyMatch(x -> x.contains("cache-context-isolation")));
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
