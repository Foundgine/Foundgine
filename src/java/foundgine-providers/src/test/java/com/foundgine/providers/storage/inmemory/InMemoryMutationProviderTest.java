package com.foundgine.providers.storage.inmemory;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.mutation.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;

import org.junit.jupiter.api.Test;

import java.util.*;

/** The caller is tenant 7; row 2 belongs to tenant 8 and row 3 to nobody. */
class InMemoryMutationProviderTest {
    private static final EntityId CUSTOMER = new EntityId(1);
    private static final FieldId ID = new FieldId(1);
    private static final FieldId TENANT = new FieldId(2);
    private static final FieldId BALANCE = new FieldId(3);
    private List<FieldId> conflicts = List.of(ID);
    private static final String SEED = "1,7,10;2,8,10;3,null,10;4,7,99";
    private static final SemanticFilterExpression ALL_TENS =
            new SemanticFieldFilter(BALANCE, SemanticFilterOperator.EQ, 10);

    private final InMemoryDataSet data =
            new InMemoryDataSet()
                    .add(row(1, 7, 10))
                    .add(row(2, 8, 10))
                    .add(row(3, null, 10))
                    .add(row(4, 7, 99));

    @Test
    void updateChangesOnlyTheCallersRows() {
        run(SemanticMutationKind.UPDATE, ALL_TENS, Map.of(BALANCE, 20));
        assertEquals("1,7,20;2,8,10;3,null,10;4,7,99", table());
    }

    @Test
    void deleteRemovesOnlyTheCallersRows() {
        run(SemanticMutationKind.DELETE, ALL_TENS, Map.of());
        assertEquals("2,8,10;3,null,10;4,7,99", table());
    }

    @Test
    void anOrFilterCannotWidenTheWrite() {
        var two = new SemanticFieldFilter(ID, SemanticFilterOperator.EQ, 2);
        var three = new SemanticFieldFilter(ID, SemanticFilterOperator.EQ, 3);
        run(SemanticMutationKind.DELETE, new SemanticOrFilter(List.of(two, three)), Map.of());
        assertEquals(SEED, table());
    }

    @Test
    void createForAnotherTenantIsRefused() {
        assertThrows(
                MutationNotAppliedException.class,
                () -> run(SemanticMutationKind.CREATE, null, Map.of(ID, 5, TENANT, 8, BALANCE, 1)));
        assertEquals(SEED, table());
        run(SemanticMutationKind.CREATE, null, Map.of(ID, 5, TENANT, 7, BALANCE, 1));
        assertEquals(SEED + ";5,7,1", table());
    }

    @Test
    void updateCannotMoveARowToAnotherTenant() {
        assertThrows(
                MutationNotAppliedException.class,
                () -> run(SemanticMutationKind.UPDATE, ALL_TENS, Map.of(TENANT, 8)));
        assertEquals(SEED, table());
    }

    @Test
    void upsertCannotOverwriteAnotherTenantsRow() {
        var result = run(SemanticMutationKind.UPSERT, null, Map.of(ID, 2, TENANT, 7, BALANCE, 1));
        assertEquals(0, result.results().get(0).affectedRows());
        assertEquals(SEED, table());
    }

    @Test
    void upsertWithNothingToUpdateAffectsNoRow() {
        conflicts = List.of(ID, TENANT);
        var result = run(SemanticMutationKind.UPSERT, null, Map.of(ID, 1, TENANT, 7));
        assertEquals(0, result.results().get(0).affectedRows());
        assertEquals(SEED, table());
    }

    @Test
    void aDuplicateKeyIsNotApplied() {
        assertThrows(
                MutationNotAppliedException.class,
                () -> run(SemanticMutationKind.CREATE, null, Map.of(ID, 2, TENANT, 7, BALANCE, 1)));
        assertEquals(SEED, table());
    }

    @Test
    void aMissingClaimWritesNothing() {
        var provider = new InMemoryMutationExecutionProvider(metadata(), data);
        var ir = lower(SemanticMutationKind.DELETE, ALL_TENS, Map.of());
        assertThrows(
                RuntimeException.class,
                () -> provider.executeBatch(ir, new ExecutionContext(Map.of())));
        assertEquals(SEED, table());
    }

    private MutationBatchResult run(
            SemanticMutationKind kind, SemanticFilterExpression filter, Map<FieldId, Object> values) {
        return new InMemoryMutationExecutionProvider(metadata(), data)
                .executeBatch(
                        lower(kind, filter, values),
                        new ExecutionContext(Map.of("context.TenantId", 7)));
    }

    private ExecutionMutationIR lower(
            SemanticMutationKind kind, SemanticFilterExpression filter, Map<FieldId, Object> values) {
        var fields =
                values.entrySet().stream()
                        .map(e -> new SemanticMutationField(e.getKey(), e.getValue()))
                        .toList();
        var operation =
                new SemanticMutationPlan.SemanticMutationOperationPlan(
                        "0",
                        CUSTOMER,
                        kind,
                        fields,
                        filter,
                        kind == SemanticMutationKind.UPSERT ? conflicts : List.of(),
                        kind == SemanticMutationKind.DELETE ? List.of() : List.of(ID),
                        List.of());
        var schema = schema();
        var plan = new SemanticMutationPlan(List.of(operation), List.of());
        return new SemanticMutationExecutionLowerer(schema)
                .lower(new MutationAuthorizer(schema, policy()).authorize(plan));
    }

    private String table() {
        return String.join(
                ";",
                data.get(CUSTOMER).stream()
                        .map(r -> r.values().get(ID) + "," + r.values().get(TENANT) + "," + r.values().get(BALANCE))
                        .sorted()
                        .toList());
    }

    private static InMemoryRow row(int id, Integer tenant, int balance) {
        var values = new LinkedHashMap<FieldId, Object>();
        values.put(ID, id);
        values.put(TENANT, tenant);
        values.put(BALANCE, balance);
        return new InMemoryRow(CUSTOMER, values);
    }

    private static MetadataRegistry metadata() {
        var registry = new MetadataRegistry();
        var columns = new ArrayList<ColumnMetadata>();
        var fields = new ArrayList<FieldMetadata>();
        var names = new String[] {"Id", "TenantId", "Balance"};
        var ids = new FieldId[] {ID, TENANT, BALANCE};
        for (int i = 0; i < ids.length; i++) {
            var column = new ColumnId(101 + i);
            columns.add(new ColumnMetadata(column, names[i]));
            fields.add(
                    new FieldMetadata(
                            ids[i], names[i], Integer.class, new ColumnReference(CUSTOMER, column),
                            null, false, List.of()));
        }
        registry.register(
                new EntityMetadata(
                        CUSTOMER, "Customer", columns, "Customer", fields,
                        new ColumnReference(CUSTOMER, new ColumnId(101)), null, false, null, List.of()));
        return registry;
    }

    private static MutationSchema schema() {
        var entity = metadata().getEntity(CUSTOMER);
        var fields = new LinkedHashMap<FieldId, ColumnId>();
        for (var f : entity.effectiveFields()) fields.put(f.id(), f.column().columnId());
        return new MutationSchema() {
            @Override
            public MutationEntitySchema getEntity(EntityId id) {
                return new MutationEntitySchema(
                        id, entity.name(), Set.copyOf(fields.values()), Map.copyOf(fields),
                        entity.primaryKey().columnId());
            }

            @Override
            public MutationRelationshipSchema getRelationship(RelationshipId id) {
                throw new UnsupportedOperationException();
            }
        };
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
}
