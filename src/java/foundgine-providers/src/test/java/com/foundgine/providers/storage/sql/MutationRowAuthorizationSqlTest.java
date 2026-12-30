package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.mutation.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.providers.storage.sql.mutation.*;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Writes must obey the row rules of the rows they change and of the related rows their filter reads. */
class MutationRowAuthorizationSqlTest {
    private static final EntityId CUSTOMER = new EntityId(1);
    private static final EntityId ACCOUNT = new EntityId(2);
    private static final FieldId ID = new FieldId(1);
    private static final FieldId TENANT = new FieldId(2);
    private static final FieldId NAME = new FieldId(3);
    private static final FieldId BALANCE = new FieldId(3);
    private static final FieldId CUSTOMER_ID = new FieldId(4);
    private static final RelationshipId ACCOUNTS = new RelationshipId(1);

    private static final SemanticFilterExpression RICH =
            new SemanticRelationshipFilter(
                    ACCOUNTS,
                    SemanticRelationshipQuantifier.SOME,
                    new SemanticFieldFilter(BALANCE, SemanticFilterOperator.EQ, 1000));

    @Test
    void updateRestrictsTargetAndRelatedRows() {
        assertRuled(compile(SemanticMutationKind.UPDATE, RICH), 2);
    }

    @Test
    void deleteRestrictsTargetAndRelatedRows() {
        assertRuled(compile(SemanticMutationKind.DELETE, RICH), 2);
    }

    @Test
    void aggregateFilteredDeleteRestrictsCountedRows() {
        assertRuled(
                compile(
                        SemanticMutationKind.DELETE,
                        new SemanticAggregateFilter(
                                ACCOUNTS,
                                SemanticFilterAggregate.COUNT,
                                null,
                                SemanticAggregateFilterOperator.GT,
                                1)),
                2);
    }

    @Test
    void upsertDoesNotOverwriteRowsOutsideTheRule() {
        assertRuled(compile(SemanticMutationKind.UPSERT, null), 1);
    }

    @Test
    void batchedPostgresKeepsRuleParametersUniqueAcrossStatements() {
        var batch =
                new PostgresBatchedMutationCompiler(metadata())
                        .compile(
                                ir(
                                        SemanticMutationKind.UPDATE, RICH,
                                        SemanticMutationKind.DELETE, RICH));
        var claims =
                batch.parameters().stream()
                        .filter(p -> "context.TenantId".equals(p.contextPath()))
                        .toList();
        assertEquals(4, claims.size(), batch.commandText());
        assertEquals(4, claims.stream().map(p -> p.name()).distinct().count(), batch.commandText());
    }

    @Test
    void batchedPostgresSendsRuledUpsertsToTheSequentialPath() {
        assertNull(
                new PostgresBatchedMutationCompiler(metadata())
                        .tryCompile(ir(SemanticMutationKind.UPSERT, null)));
    }

    @Test
    void planChangedAfterCompilationIsRefused() {
        compile(SemanticMutationKind.UPDATE, RICH).ensureIntegrity();
        var batch =
                new PostgresBatchedMutationCompiler(metadata())
                        .compile(ir(SemanticMutationKind.UPDATE, RICH));
        batch.ensureIntegrity();
        var handBuilt = new SqlMutationPlan("SELECT 1", List.of(), List.of());
        assertThrows(
                com.foundgine.core.execution.mutation.MutationNotAppliedException.class,
                handBuilt::ensureIntegrity);
    }

    @Test
    void compiledRulesMustMatchTheOperation() {
        var operation = ir(SemanticMutationKind.UPDATE, RICH).operations().get(0);
        var enforced = compile(SemanticMutationKind.UPDATE, RICH).enforced();
        MutationAuthority.require(operation, enforced);
        var missing =
                new MutationAuthority(enforced.entity(), enforced.kind(), null, enforced.values());
        assertThrows(
                com.foundgine.core.execution.mutation.MutationNotAppliedException.class,
                () -> MutationAuthority.require(operation, missing));
        assertThrows(
                com.foundgine.core.execution.mutation.MutationNotAppliedException.class,
                () -> MutationAuthority.require(operation, null));
    }

    @Test
    void createMustNameTheCallersTenant() {
        var context = new ExecutionContext(Map.of("context.TenantId", 7));
        NewValueCheck.requireAll(write(SemanticMutationKind.CREATE, TENANT, 7), context);
        assertDenied(write(SemanticMutationKind.CREATE, TENANT, 8), context);
        assertDenied(write(SemanticMutationKind.CREATE, NAME, 1), context);
        assertDenied(write(SemanticMutationKind.CREATE, TENANT, null), context);
        assertDenied(write(SemanticMutationKind.UPSERT, TENANT, 8), context);
    }

    @Test
    void updateCannotMoveARowToAnotherTenant() {
        var context = new ExecutionContext(Map.of("context.TenantId", 7));
        NewValueCheck.requireAll(write(SemanticMutationKind.UPDATE, NAME, 1), context);
        NewValueCheck.requireAll(write(SemanticMutationKind.UPDATE, TENANT, 7), context);
        assertDenied(write(SemanticMutationKind.UPDATE, TENANT, 8), context);
    }

    @Test
    void batchedPostgresCarriesTheNewValueCheck() {
        var batch =
                new PostgresBatchedMutationCompiler(metadata())
                        .compile(ir(SemanticMutationKind.UPDATE, RICH, SemanticMutationKind.DELETE, RICH));
        assertEquals(1, batch.newValueChecks().size());
    }

    private static void assertDenied(List<NewValueCheck> checks, ExecutionContext context) {
        assertThrows(
                com.foundgine.core.execution.mutation.MutationNotAppliedException.class, () -> NewValueCheck.requireAll(checks, context));
    }

    private static List<NewValueCheck> write(SemanticMutationKind kind, FieldId field, Object value) {
        boolean upsert = kind == SemanticMutationKind.UPSERT;
        var fields = new java.util.ArrayList<SemanticMutationField>();
        if (upsert) fields.add(new SemanticMutationField(ID, 1));
        fields.add(new SemanticMutationField(field, value));
        var plan =
                new SemanticMutationPlan.SemanticMutationOperationPlan(
                        "0",
                        CUSTOMER,
                        kind,
                        fields,
                        kind == SemanticMutationKind.UPDATE ? RICH : null,
                        upsert ? List.of(ID) : List.of(),
                        List.of(ID),
                        List.of());
        var schema = schema();
        var authorized =
                new MutationAuthorizer(schema, policy())
                        .authorize(new SemanticMutationPlan(List.of(plan), List.of()));
        var lowered = new SemanticMutationExecutionLowerer(schema).lower(authorized);
        return ((SqlMutationPlan) new SqlMutationCompiler(metadata()).compile(lowered).operations().get(0))
                .newValueChecks();
    }

    private static void assertRuled(SqlMutationPlan plan, int expectedRules) {
        var claims =
                plan.parameters().stream()
                        .filter(p -> "context.TenantId".equals(p.contextPath()))
                        .toList();
        assertEquals(expectedRules, claims.size(), plan.commandText());
        for (var claim : claims)
            assertTrue(plan.commandText().contains("\"TenantId\" = @" + claim.name()), plan.commandText());
        assertEquals(
                plan.parameters().size(),
                plan.parameters().stream().map(p -> p.name()).distinct().count());
    }

    private static SqlMutationPlan compile(SemanticMutationKind kind, SemanticFilterExpression filter) {
        return (SqlMutationPlan) new SqlMutationCompiler(metadata()).compile(ir(kind, filter)).operations().get(0);
    }

    private static ExecutionMutationIR ir(Object... kindsAndFilters) {
        var operations = new java.util.ArrayList<SemanticMutationPlan.SemanticMutationOperationPlan>();
        for (int i = 0; i < kindsAndFilters.length; i += 2) {
            var kind = (SemanticMutationKind) kindsAndFilters[i];
            boolean delete = kind == SemanticMutationKind.DELETE;
            boolean upsert = kind == SemanticMutationKind.UPSERT;
            List<SemanticMutationField> fields =
                    delete
                            ? List.of()
                            : upsert
                                    ? List.of(
                                            new SemanticMutationField(ID, 1),
                                            new SemanticMutationField(NAME, "new"))
                                    : List.of(new SemanticMutationField(NAME, "new"));
            operations.add(
                    new SemanticMutationPlan.SemanticMutationOperationPlan(
                            String.valueOf(i / 2),
                            CUSTOMER,
                            kind,
                            fields,
                            (SemanticFilterExpression) kindsAndFilters[i + 1],
                            upsert ? List.of(ID) : List.of(),
                            delete ? List.of() : List.of(ID),
                            List.of()));
        }
        var schema = schema();
        var authorized =
                new MutationAuthorizer(schema, policy())
                        .authorize(new SemanticMutationPlan(operations, List.of()));
        return new SemanticMutationExecutionLowerer(schema).lower(authorized);
    }

    private static ISemanticAuthorizationPolicy policy() {
        var rule =
                AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.contextParameter("context"), "TenantId"));
        return new ISemanticAuthorizationPolicy() {
            @Override
            public boolean canAccessEntity(EntityId id) {
                return true;
            }

            @Override
            public boolean canAccessField(EntityId id, FieldId field) {
                return true;
            }

            @Override
            public boolean canAccessRelationship(EntityId id, RelationshipId relationship) {
                return true;
            }

            @Override
            public boolean canWriteEntity(EntityId id) {
                return true;
            }

            @Override
            public boolean canWriteField(EntityId id, FieldId field) {
                return true;
            }

            @Override
            public AuthorizationPredicate getPredicate(EntityId id, AuthorizationOperation operation) {
                return rule;
            }
        };
    }

    private static MutationSchema schema() {
        var metadata = metadata();
        return new MutationSchema() {
            @Override
            public MutationEntitySchema getEntity(EntityId id) {
                var entity = metadata.getEntity(id);
                var fields = new java.util.LinkedHashMap<FieldId, ColumnId>();
                for (var f : entity.effectiveFields()) fields.put(f.id(), f.column().columnId());
                return new MutationEntitySchema(
                        id,
                        entity.name(),
                        Set.copyOf(fields.values()),
                        Map.copyOf(fields),
                        entity.primaryKey().columnId());
            }

            @Override
            public MutationRelationshipSchema getRelationship(RelationshipId id) {
                return new MutationRelationshipSchema(
                        ACCOUNTS, CUSTOMER, ACCOUNT, "Accounts", new ColumnId(101), new ColumnId(204));
            }
        };
    }

    private static MetadataRegistry metadata() {
        var registry = new MetadataRegistry();
        registry.register(
                entity(CUSTOMER, "Customer", new FieldId[] {ID, TENANT, NAME}, "Id", "TenantId", "Name"));
        registry.register(
                entity(
                        ACCOUNT,
                        "Account",
                        new FieldId[] {ID, TENANT, BALANCE, CUSTOMER_ID},
                        "Id",
                        "TenantId",
                        "Balance",
                        "CustomerId"));
        registry.register(
                new RelationshipMetadata(
                        ACCOUNTS,
                        CUSTOMER,
                        ACCOUNT,
                        "Accounts",
                        new ColumnReference(CUSTOMER, new ColumnId(101)),
                        new ColumnReference(ACCOUNT, new ColumnId(204))));
        return registry;
    }

    private static EntityMetadata entity(
            EntityId id, String name, FieldId[] fieldIds, String... names) {
        var columns = new java.util.ArrayList<ColumnMetadata>();
        var fields = new java.util.ArrayList<FieldMetadata>();
        for (int i = 0; i < names.length; i++) {
            var columnId = new ColumnId(id.value() * 100 + i + 1);
            columns.add(new ColumnMetadata(columnId, names[i]));
            fields.add(
                    new FieldMetadata(
                            fieldIds[i], names[i], Integer.class, new ColumnReference(id, columnId)));
        }
        return new EntityMetadata(
                id, name, columns, name, fields,
                new ColumnReference(id, columns.get(0).id()), null, false, null, null);
    }
}
