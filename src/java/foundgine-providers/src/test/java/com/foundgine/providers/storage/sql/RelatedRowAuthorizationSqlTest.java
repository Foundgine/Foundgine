package com.foundgine.providers.storage.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.core.semantic.ir.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.runtime.authorization.SemanticAuthorizer;

import org.junit.jupiter.api.Test;

import java.util.List;

/** Rows read only to filter or order must obey the related entity's row rule. */
class RelatedRowAuthorizationSqlTest {
    private static final EntityId CUSTOMER = new EntityId(1);
    private static final EntityId ACCOUNT = new EntityId(2);
    private static final FieldId ID = new FieldId(1);
    private static final FieldId TENANT = new FieldId(2);
    private static final FieldId BALANCE = new FieldId(3);
    private static final FieldId CUSTOMER_ID = new FieldId(4);
    private static final RelationshipId ACCOUNTS = new RelationshipId(1);

    @Test
    void relationshipFilterCarriesTheRelatedRowRule() {
        for (var quantifier : SemanticRelationshipQuantifier.values()) {
            var sql =
                    compile(
                            new SemanticQueryOptions(
                                    new SemanticRelationshipFilter(
                                            ACCOUNTS,
                                            quantifier,
                                            new SemanticFieldFilter(
                                                    BALANCE, SemanticFilterOperator.GT, 1000)),
                                    List.of(),
                                    null,
                                    null,
                                    null));
            assertSubquerySecured(sql);
        }
    }

    @Test
    void aggregateFilterCarriesTheRelatedRowRule() {
        assertSubquerySecured(
                compile(
                        new SemanticQueryOptions(
                                new SemanticAggregateFilter(
                                        ACCOUNTS,
                                        SemanticFilterAggregate.COUNT,
                                        null,
                                        SemanticAggregateFilterOperator.GT,
                                        1),
                                List.of(),
                                null,
                                null,
                                null)));
    }

    @Test
    void aggregateOrderingCarriesTheRelatedRowRule() {
        assertSubquerySecured(
                compile(
                        new SemanticQueryOptions(
                                null,
                                List.of(
                                        new SemanticOrderTerm(
                                                BALANCE,
                                                SemanticSortDirection.DESC,
                                                List.of(ACCOUNTS),
                                                SemanticOrderAggregate.MAX)),
                                10,
                                null,
                                null)));
    }

    private static void assertSubquerySecured(String sql) {
        int subquery = sql.indexOf("(SELECT ");
        assertTrue(subquery >= 0, sql);
        assertTrue(sql.substring(subquery).contains("\"TenantId\" = @auth"), sql);
    }

    private static String compile(SemanticQueryOptions options) {
        var contract =
                new SemanticContractSnapshot(
                        new SemanticModelBuilder()
                                .entity(
                                        CUSTOMER,
                                        "Customer",
                                        e ->
                                                e.identity(ID, "Id")
                                                        .field(TENANT, "TenantId", Integer.class)
                                                        .relationship(
                                                                ACCOUNTS,
                                                                "Accounts",
                                                                ACCOUNT,
                                                                RelationshipCardinality.MANY))
                                .entity(
                                        ACCOUNT,
                                        "Account",
                                        e ->
                                                e.identity(ID, "Id")
                                                        .field(TENANT, "TenantId", Integer.class)
                                                        .field(BALANCE, "Balance", Integer.class))
                                .build()
                                .freeze());
        var tenantRule =
                AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.contextParameter("context"), "TenantId"));
        var policy =
                new ISemanticAuthorizationPolicy() {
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
                    public AuthorizationPredicate getPredicate(
                            EntityId id, AuthorizationOperation operation) {
                        return tenantRule;
                    }
                };
        var root =
                new SemanticReadNode(
                        1, CUSTOMER, List.of(ID), null, null, List.of(), options, null, List.of());
        var authorized =
                new SemanticAuthorizer(policy)
                        .authorize(contract, new SemanticOperation(root))
                        .root();
        var planNode =
                new SemanticPlanNode(
                        1,
                        ExecutionOperation.SCAN,
                        CUSTOMER,
                        authorized.fields(),
                        null,
                        null,
                        List.of(),
                        authorized.queryOptions(),
                        authorized.authorization(),
                        null,
                        null,
                        -1,
                        AggregateExecutionStrategy.DEFAULT);
        var plan =
                new SemanticPlan(
                        planNode,
                        List.of(),
                        new SemanticPlanAuthorizationBinding("test", "test"));
        return new SqlCompiler(metadata()).compile(plan).commandText();
    }

    private static MetadataRegistry metadata() {
        var registry = new MetadataRegistry();
        registry.register(entity(CUSTOMER, "Customer", new FieldId[] {ID, TENANT}, "Id", "TenantId"));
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
                            fieldIds[i],
                            names[i],
                            Integer.class,
                            new ColumnReference(id, columnId)));
        }
        return new EntityMetadata(
                id,
                name,
                columns,
                name,
                fields,
                new ColumnReference(id, columns.get(0).id()),
                null,
                false,
                null,
                null);
    }
}
