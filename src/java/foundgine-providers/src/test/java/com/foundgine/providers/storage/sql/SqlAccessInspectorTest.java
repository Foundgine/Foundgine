package com.foundgine.providers.storage.sql;

import com.foundgine.providers.storage.sql.SqlPaginationPlan;
import com.foundgine.providers.storage.sql.SqlColumnBinding;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.AccessConformance.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;
import com.foundgine.providers.storage.sql.security.SqlAccessInspector;
import com.foundgine.providers.storage.sql.security.SqlAccessInspector.SqlAccessDialect;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.*;

/** Mirrors SqlAccessInspectorTests.cs. */
class SqlAccessInspectorTest {
    private static final Metadata MODEL = new Metadata();
    private static final List<String> SHAPES = List.of(
            "plain", "optional", "page", "offset", "sorted", "in", "null", "not-null", "or", "rule-or", "rule-not",
            "comparisons", "single-table",
            // Related rows: each is read by a subquery.
            "some", "none", "all", "count", "count-where", "min", "max", "any-of", "has-orders", "no-orders",
            "order-count", "order-max",
            // First pages that return hidden values to build the cursor.
            "hidden-cursor", "top-count", "top-max", "top-hidden-key");

    @Test
    void commandTextsGetTheSharedVerdicts() throws IOException {
        var vectors = new ObjectMapper().readTree(
                Files.readString(Path.of("../../conformance/sql-access-inspector-vectors.json")));
        for (var item : vectors.get("cases")) {
            var columns = new ArrayList<SqlColumnBinding>();
            for (var x : item.get("columns"))
                columns.add(new SqlColumnBinding(x.get("result").asText(),
                        new EntityId(x.get("entity").asLong()), new FieldId(x.get("field").asLong()),
                        x.get("column").asText(), x.get("node").asInt(), x.path("cursor").asBoolean()));
            var parameters = new ArrayList<SqlParameterBinding>();
            for (var x : item.get("parameters"))
                parameters.add(new SqlParameterBinding(x.get("name").asText(), value(x.get("value")), null,
                        x.has("context") ? x.get("context").asText() : null));
            var dialect = item.get("dialect").asText().equals("sqlite")
                    ? SqlAccessDialect.SQLITE : SqlAccessDialect.POSTGRES;
            var plan = new SqlPlan(item.get("sql").asText(), columns, parameters, null, null);
            var gate = gate(dialect, item.get("optional").asBoolean());

            assertEquals(item.get("expected").asText(),
                    verdict(gate, ExecutionManifest.from(read(item.get("authority").asText())), plan), item.get("name").asText());
        }
    }

    private static Object value(JsonNode node) {
        if (node == null) return null;
        return node.isNumber() ? (Object) node.asInt() : node.asText();
    }

    // The page values the runtime puts in the context for this authority.
    private static ExecutionContext page(ExecutionManifest manifest) {
        var root = manifest.nodes().stream().filter(x -> x.parentId() == null).findFirst().orElseThrow();
        var values = new java.util.LinkedHashMap<String, Object>(java.util.Map.of("context.TenantId", 7));
        if (root.limit() != null) values.put(ExecutionContextKeys.PAGINATION_LIMIT, root.limit());
        if (root.offset() != null) values.put(ExecutionContextKeys.PAGINATION_OFFSET, root.offset());
        return new ExecutionContext(values);
    }

    @Test
    void whatTheCompilerWritesIsApproved() {
        for (var shape : SHAPES) {
            var ir = read(shape);
            var plan = compile(ir, shape);
            for (var dialect : SqlAccessDialect.values()) {
                var gate = gate(dialect, shape.equals("optional"));
                var manifest = ExecutionManifest.from(ir);
                assertEquals("approved", verdict(gate, manifest, plan), shape);
                gate.ensureApproved(
                        gate.approve("test", manifest, plan, page(manifest)), manifest, plan, page(manifest));
            }
        }
    }

    @Test
    void noSingleTokenChangeIsApproved() {
        var pattern = Pattern.compile("\"[^\"]*\"|@\\w+|[A-Z]+|<>|>=|<=|\\S");
        for (var shape : SHAPES) {
            var ir = read(shape);
            var plan = compile(ir, shape);
            var manifest = ExecutionManifest.from(ir);
            var gate = gate(SqlAccessDialect.POSTGRES, shape.equals("optional"));
            var tokens = pattern.matcher(plan.commandText()).results().map(x -> x.group()).toList();
            var replacements = new ArrayList<String>(new LinkedHashSet<>(tokens));
            replacements.addAll(List.of("AND", "OR", "NOT", "=", "<>", ">", "LEFT", "INNER", "ASC", "DESC"));
            replacements.add(null);
            var survivors = new ArrayList<String>();
            // Below a paged root only the children's rules are left in WHERE, so writing it as AND moves them into
            // the inner join's ON clause, which reads the same rows.
            int equivalent = -1;
            if (plan.commandText().contains("FROM (SELECT"))
                for (int i = tokens.lastIndexOf("JOIN"); i < tokens.size() && equivalent < 0; i++)
                    if (tokens.get(i).equals("WHERE")) equivalent = i;

            for (int i = 0; i < tokens.size(); i++) {
                for (var replacement : replacements) {
                    var token = tokens.get(i);
                    if (Objects.equals(replacement, token)) continue;
                    if (i == equivalent && "AND".equals(replacement)) continue;
                    var changed = new ArrayList<>(tokens);
                    changed.set(i, replacement);
                    var text = String.join(" ", changed.stream().filter(Objects::nonNull).toList());
                    var mutant = new SqlPlan(text, plan.columns(), plan.parameters(), plan.pagination(),
                            plan.authorization());
                    if (verdict(gate, manifest, mutant).equals("approved")) survivors.add(text);
                }
            }
            assertEquals(List.of(), survivors, shape);
        }
    }

    @Test
    void aCursorValueNeedsTheHostToAllowIt() {
        for (var shape : List.of("hidden-cursor", "top-count", "top-max")) {
            var ir = read(shape);
            assertEquals("access.output.unauthorized", verdict(gate(SqlAccessDialect.POSTGRES, false, false),
                    ExecutionManifest.from(ir), compile(ir, shape)), shape);
        }
    }

    @Test
    void aPageCompilesWhenThePlanRequiresInvariants() {
        for (var shape : List.of("page", "hidden-cursor", "top-count", "top-max", "top-hidden-key")) {
            var ir = read(shape);
            var required = new ExecutionIR(ir.root(), List.of(SecurityInvariantIds.PARAMETERIZED_VALUES),
                    ir.authorizationBinding());
            assertDoesNotThrow(() -> new SqlCompiler(MODEL).compile(required), shape);
        }
    }

    // Only the returned copy of the sort loses its row rule; ORDER BY keeps it.
    @Test
    void aCursorAggregateMustKeepItsRowRule() {
        var ir = read("top-count");
        var plan = compile(ir, "top-count");
        var rule = Pattern.compile("( AND \\(+\"a1_agg\"\\.\"tenant_id\" = @\\w+\\)+)\\) AS ")
                .matcher(plan.commandText());
        assertTrue(rule.find(), plan.commandText());
        var text = plan.commandText().substring(0, rule.start(1)) + plan.commandText().substring(rule.end(1));
        var forged = new SqlPlan(text, plan.columns(), plan.parameters(), plan.pagination(), null);

        assertEquals("access.output.unauthorized",
                verdict(gate(SqlAccessDialect.POSTGRES, false), ExecutionManifest.from(ir), forged));
    }

    @Test
    void aColumnMarkedAsACursorMustBeASortOfAFirstPage() {
        for (var shape : List.of("top-count", "offset")) {
            var ir = read(shape);
            var plan = compile(ir, shape);
            var columns = new ArrayList<>(plan.columns());
            columns.add(new SqlColumnBinding("__fg_cursor_x", new EntityId(1), new FieldId(13), "status", 1, true));
            var forged = new SqlPlan(
                    plan.commandText().replace(" FROM (SELECT", ", \"t1\".\"status\" AS \"__fg_cursor_x\" FROM (SELECT"),
                    columns, plan.parameters(), plan.pagination(), null);

            assertEquals("access.output.unauthorized",
                    verdict(gate(SqlAccessDialect.POSTGRES, false), ExecutionManifest.from(ir), forged), shape);
        }
    }

    @Test
    void changingWhatGoesIntoTheCursorEndsTheApproval() {
        var ir = read("top-count");
        var plan = compile(ir, "top-count");
        var manifest = ExecutionManifest.from(ir);
        var gate = gate(SqlAccessDialect.POSTGRES, false);
        var approval = gate.approve("test", manifest, plan, page(manifest));
        var paging = plan.pagination();
        var changed = new SqlPlan(plan.commandText(), plan.columns(), plan.parameters(),
                new SqlPaginationPlan(paging.first(), List.of(paging.cursorValues().get(0)), paging.after()),
                null);

        assertThrows(RejectedException.class,
                () -> gate.ensureApproved(approval, manifest, changed, page(manifest)));
    }

    @Test
    void aRelationshipToTheSameEntityJoinsTheChildAlias() {
        var child = node(2, ExecutionOperation.TRAVERSE, 3, List.of(new FieldId(31)), 8L, List.of(), null, null);
        var options = new SemanticQueryOptions(
                new SemanticRelationshipFilter(new RelationshipId(8), SemanticRelationshipQuantifier.SOME,
                        new SemanticFieldFilter(new FieldId(31), SemanticFilterOperator.EQ, 2)),
                null, null, null, null, List.of(new RelatedRowAuthorization(new RelationshipId(8), null)));
        var root = node(1, ExecutionOperation.SCAN, 3, List.of(new FieldId(31)), null, List.of(child), options, null);

        var sql = new SqlCompiler(MODEL).compile(ir(root)).commandText();

        assertTrue(sql.contains("ON \"t1\".\"id\" = \"t2\".\"manager_id\""), sql);
        assertTrue(sql.contains("WHERE \"t1\".\"id\" = \"s0\".\"manager_id\""), sql);
    }

    @Test
    void aSubqueryThatDropsItsRowRuleIsRefused() {
        var ir = read("some");
        var plan = compile(ir, "some");
        var rule = Pattern.compile("(\"s0\"\\.\"customer_id\") AND \\(+\"s0\"\\.\"tenant_id\" = @(\\w+)\\)+")
                .matcher(plan.commandText());
        assertTrue(rule.find(), plan.commandText());
        var forged = new SqlPlan(plan.commandText().replace(rule.group(), rule.group(1)), plan.columns(),
                plan.parameters().stream().filter(x -> !x.name().equals(rule.group(2))).toList(), null, null);

        assertEquals("access.predicate.mismatch",
                verdict(gate(SqlAccessDialect.POSTGRES, false), ExecutionManifest.from(ir), forged));
    }

    @Test
    void aContextValueReadOnlyInsideASubqueryIsCaptured() {
        var ir = read("some");
        var plan = compile(ir, "some");
        var manifest = ExecutionManifest.from(ir);
        var gate = gate(SqlAccessDialect.POSTGRES, false);
        var approval = gate.approve("test", manifest, plan, page(manifest));
        var other = new ExecutionContext(Map.of("context.TenantId", 8));

        assertThrows(RejectedException.class, () -> gate.ensureApproved(approval, manifest, plan, other));
    }

    @Test
    void aNestedSubqueryMustStayTiedToTheOneAroundIt() {
        var reports = new RelationshipId(8);
        var filter = new SemanticRelationshipFilter(reports, SemanticRelationshipQuantifier.SOME,
                new SemanticRelationshipFilter(reports, SemanticRelationshipQuantifier.NONE,
                        field(31, SemanticFilterOperator.EQ, 2)));
        var options = new SemanticQueryOptions(filter, null, null, null, null,
                List.of(new RelatedRowAuthorization(reports, null)));
        var ir = ir(node(1, ExecutionOperation.SCAN, 3, List.of(new FieldId(31)), null, List.of(), options, null));
        var plan = new SqlCompiler(MODEL).compile(ir);
        var manifest = ExecutionManifest.from(ir);
        var employee = new EntityId(3);
        var capabilities = new EnumMap<Guarantee, Level>(Guarantee.class);
        for (var g : Guarantee.values()) capabilities.put(g, Level.VERIFIED);
        var gate = new Gate(List.of(new Registration(
                "test", new SqlAccessInspector(MODEL, SqlAccessDialect.POSTGRES), capabilities,
                new StorageBinding(
                        List.of(new StorageEntity(employee, "employee",
                                List.of(new StorageColumn(new FieldId(31), "Id", "id")))),
                        List.of(new StorageRelationship(reports, "id", "manager_id", false, employee))),
                null)));

        assertEquals("approved", verdict(gate, manifest, plan));

        // The inner rows now hang off the root instead of the rows around them.
        var tied = "\"s0\".\"id\" = \"s1\".\"manager_id\"";
        assertTrue(plan.commandText().contains(tied), plan.commandText());
        var forged = new SqlPlan(plan.commandText().replace(tied, "\"t1\".\"id\" = \"s1\".\"manager_id\""),
                plan.columns(), plan.parameters(), null, null);
        assertEquals("access.unprovable", verdict(gate, manifest, forged));
    }

    @Test
    void aCountWrittenAsExistenceIsWhatWasTested() {
        var has = compile(read("has-orders"), "has-orders").commandText();
        var none = compile(read("no-orders"), "no-orders").commandText();
        assertTrue(has.contains("(EXISTS (SELECT 1 "), has);
        assertTrue(none.contains("(NOT EXISTS (SELECT 1 "), none);
    }

    private static String verdict(Gate gate, ExecutionManifest manifest, SqlPlan plan) {
        try {
            gate.approve("test", manifest, plan, page(manifest));
            return "approved";
        } catch (RejectedException e) {
            return e.code();
        }
    }

    private static SqlPlan compile(ExecutionIR ir, String shape) {
        return new SqlCompiler(MODEL, new SqlCompilerOptions(shape.equals("optional"))).compile(ir);
    }

    private static Gate gate(SqlAccessDialect dialect, boolean optional) {
        return gate(dialect, optional, true);
    }

    private static Gate gate(SqlAccessDialect dialect, boolean optional, boolean cursor) {
        var capabilities = new EnumMap<Guarantee, Level>(Guarantee.class);
        for (var g : Guarantee.values()) capabilities.put(g, Level.VERIFIED);
        var entities = new ArrayList<StorageEntity>();
        for (long id : new long[] {1, 2}) {
            var e = MODEL.getEntity(new EntityId(id));
            entities.add(new StorageEntity(e.entityId(), e.effectiveStorageName(), e.effectiveFields().stream()
                    .map(f -> new StorageColumn(f.id(), f.name(), e.columns().stream()
                            .filter(c -> c.id().equals(f.column().columnId())).findFirst().orElseThrow()
                            .effectiveStorageName()))
                    .toList(), "id", cursor));
        }
        var binding = new StorageBinding(entities,
                List.of(new StorageRelationship(new RelationshipId(7), "id", "customer_id", optional, new EntityId(2))));
        return new Gate(List.of(new Registration(
                "test", new SqlAccessInspector(MODEL, dialect), capabilities, binding, null)));
    }

    private static AuthorizationPredicate column(String member) {
        return AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("row"), member);
    }

    private static final AuthorizationPredicate TENANT = AuthorizationPredicate.equal(column("TenantId"),
            AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("context"), "TenantId"));

    private static ExecutionIRNode node(int id, ExecutionOperation operation, long entity, List<FieldId> fields,
            Long relationship, List<ExecutionIRNode> children, SemanticQueryOptions options,
            AuthorizationPredicate rule) {
        return new ExecutionIRNode(id, operation, new EntityId(entity), fields,
                relationship == null ? null : new RelationshipId(relationship), null, children, options, rule, null);
    }

    private static ExecutionIR ir(ExecutionIRNode root) {
        return new ExecutionIR(root, List.of(),
                new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));
    }

    private static SemanticFieldFilter field(long id, SemanticFilterOperator op, Object value) {
        return new SemanticFieldFilter(new FieldId(id), op, value);
    }

    private static ExecutionIR read(String shape) {
        var open = field(13, SemanticFilterOperator.EQ, "open");
        SemanticFilterExpression filter = switch (shape) {
            case "in" -> field(13, SemanticFilterOperator.IN, List.of("open", "held"));
            case "null" -> field(13, SemanticFilterOperator.EQ, null);
            case "not-null" -> field(13, SemanticFilterOperator.NEQ, null);
            case "or" -> new SemanticOrFilter(List.of(open, field(14, SemanticFilterOperator.GT, 5)));
            case "comparisons" -> new SemanticAndFilter(List.of(
                    field(14, SemanticFilterOperator.GTE, 1), field(14, SemanticFilterOperator.LT, 9),
                    field(14, SemanticFilterOperator.LTE, 8), field(13, SemanticFilterOperator.NEQ, "closed")));
            case "some" -> has(SemanticRelationshipQuantifier.SOME);
            case "none" -> has(SemanticRelationshipQuantifier.NONE);
            case "all" -> has(SemanticRelationshipQuantifier.ALL);
            case "count" -> aggregate(SemanticFilterAggregate.COUNT, null, SemanticAggregateFilterOperator.GT, 3, null);
            case "count-where" -> aggregate(SemanticFilterAggregate.COUNT, null, SemanticAggregateFilterOperator.LTE, 3,
                    field(21, SemanticFilterOperator.GT, 100));
            case "min" -> aggregate(SemanticFilterAggregate.MIN, 21L, SemanticAggregateFilterOperator.GTE, 4, null);
            case "max" -> aggregate(SemanticFilterAggregate.MAX, 21L, SemanticAggregateFilterOperator.LT, 4, null);
            case "any-of" -> new SemanticOrFilter(List.of(open, has(SemanticRelationshipQuantifier.SOME)));
            case "has-orders" -> aggregate(SemanticFilterAggregate.COUNT, null, SemanticAggregateFilterOperator.GT, 0, null);
            case "no-orders" -> aggregate(SemanticFilterAggregate.COUNT, null, SemanticAggregateFilterOperator.EQ, 0, null);
            default -> open;
        };
        var rule = switch (shape) {
            case "rule-or" -> AuthorizationPredicate.or(TENANT,
                    AuthorizationPredicate.equal(column("Status"), AuthorizationPredicate.constant("public")));
            case "rule-not" -> AuthorizationPredicate.and(TENANT, AuthorizationPredicate.not(
                    AuthorizationPredicate.equal(column("Amount"), AuthorizationPredicate.constant("5"))));
            default -> TENANT;
        };
        boolean paged = shape.equals("page") || shape.equals("hidden-cursor") || shape.equals("sorted")
                || shape.startsWith("top-");
        List<SemanticOrderTerm> order = switch (shape) {
            case "order-count", "top-count", "top-hidden-key" -> List.of(over(SemanticOrderAggregate.COUNT, SemanticSortDirection.DESC));
            case "order-max", "top-max" -> List.of(over(SemanticOrderAggregate.MAX, SemanticSortDirection.ASC));
            default -> paged ? List.of(new SemanticOrderTerm(new FieldId(13), SemanticSortDirection.DESC)) : null;
        };
        var options = new SemanticQueryOptions(filter, order,
                paged || shape.equals("offset") ? 10 : null,
                shape.equals("offset") || shape.equals("sorted") || shape.equals("offset-only") ? 5 : null, null,
                List.of(new RelatedRowAuthorization(new RelationshipId(7), TENANT)));
        var child = node(2, ExecutionOperation.TRAVERSE, 2, List.of(new FieldId(21)), 7L, List.of(), null, TENANT);
        // "page" requests the order field; "hidden-cursor" orders by it without requesting it.
        // "top-hidden-key" requests neither sort value, so the key is hidden too.
        var fields = switch (shape) {
            case "page" -> List.of(new FieldId(11), new FieldId(13));
            case "top-hidden-key" -> List.of(new FieldId(13));
            default -> List.of(new FieldId(11));
        };
        var strategy = switch (shape) {
            case "has-orders" -> AggregateExecutionStrategy.COUNT_EXISTS_SHORT_CIRCUIT;
            case "no-orders" -> AggregateExecutionStrategy.COUNT_EMPTY_SHORT_CIRCUIT;
            default -> AggregateExecutionStrategy.DEFAULT;
        };
        return ir(new ExecutionIRNode(1, ExecutionOperation.SCAN, new EntityId(1), fields, null, null,
                shape.equals("single-table") ? List.of() : List.of(child), options, rule, strategy));
    }

    private static SemanticFilterExpression has(SemanticRelationshipQuantifier quantifier) {
        return new SemanticRelationshipFilter(
                new RelationshipId(7), quantifier, field(21, SemanticFilterOperator.GT, 100));
    }

    private static SemanticFilterExpression aggregate(SemanticFilterAggregate aggregate, Long field,
            SemanticAggregateFilterOperator op, Object value, SemanticFilterExpression predicate) {
        return new SemanticAggregateFilter(new RelationshipId(7), aggregate,
                field == null ? null : new FieldId(field), op, value, predicate);
    }

    private static SemanticOrderTerm over(SemanticOrderAggregate aggregate, SemanticSortDirection direction) {
        return new SemanticOrderTerm(new FieldId(21), direction, List.of(new RelationshipId(7)), aggregate);
    }

    private record Column(long id, String name, Class<?> type, String column) {}

    private static final class Metadata implements IMetadataProvider {
        private final Map<Long, EntityMetadata> entities = Map.of(
                1L, entity(1, "Customer", "sales.customer",
                        new Column(11, "Id", Integer.class, "id"),
                        new Column(12, "TenantId", Integer.class, "tenant_id"),
                        new Column(13, "Status", String.class, "status"),
                        new Column(14, "Amount", Integer.class, "amount")),
                2L, entity(2, "Order", "order",
                        new Column(21, "Id", Integer.class, "id"),
                        new Column(22, "TenantId", Integer.class, "tenant_id"),
                        new Column(23, "CustomerId", Integer.class, "customer_id")),
                3L, entity(3, "Employee", "employee",
                        new Column(31, "Id", Integer.class, "id"),
                        new Column(32, "ManagerId", Integer.class, "manager_id")));

        private static EntityMetadata entity(long id, String name, String storage, Column... columns) {
            var entity = new EntityId(id);
            var stored = Arrays.stream(columns)
                    .map(c -> new ColumnMetadata(new ColumnId(c.id() + 100), c.name(), c.column())).toList();
            var fields = Arrays.stream(columns)
                    .map(c -> new FieldMetadata(new FieldId(c.id()), c.name(), c.type(),
                            new ColumnReference(entity, new ColumnId(c.id() + 100))))
                    .toList();
            return new EntityMetadata(entity, name, stored, storage, fields,
                    new ColumnReference(entity, new ColumnId(columns[0].id() + 100)), null, false, null, null);
        }

        public EntityMetadata getEntity(EntityId id) {
            return entities.get(id.value());
        }

        public RelationshipMetadata getRelationship(RelationshipId id) {
            boolean self = id.value() == 8;
            var source = new EntityId(self ? 3 : 1);
            var target = new EntityId(self ? 3 : 2);
            return new RelationshipMetadata(id, source, target, self ? "Reports" : "Orders",
                    new ColumnReference(source, new ColumnId(self ? 131 : 111)),
                    new ColumnReference(target, new ColumnId(self ? 132 : 123)));
        }

        public ModelMetadata getModel(ModelId id) {
            throw new UnsupportedOperationException();
        }

        public ConnectionMetadata getConnection(ConnectionId id) {
            throw new UnsupportedOperationException();
        }

        public ConversionMetadata findConversion(Class<?> source, Class<?> target) {
            return null;
        }

        public AuthorizationMetadata getAuthorization(AuthorizationId id) {
            throw new UnsupportedOperationException();
        }
    }
}
