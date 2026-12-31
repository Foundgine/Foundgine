package com.foundgine.providers.storage.sql;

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

import static org.junit.jupiter.api.Assertions.*;

/** Mirrors SqlAccessInspectorTests.cs. */
class SqlAccessInspectorTest {
    private static final Metadata MODEL = new Metadata();
    private static final List<String> SHAPES = List.of(
            "plain", "optional", "page", "offset", "sorted", "in", "null", "not-null", "or", "rule-or", "rule-not",
            "comparisons", "single-table");

    @Test
    void commandTextsGetTheSharedVerdicts() throws IOException {
        var vectors = new ObjectMapper().readTree(
                Files.readString(Path.of("../../conformance/sql-access-inspector-vectors.json")));
        for (var item : vectors.get("cases")) {
            var columns = new ArrayList<SqlColumnBinding>();
            for (var x : item.get("columns"))
                columns.add(new SqlColumnBinding(x.get("result").asText(),
                        new EntityId(x.get("entity").asLong()), new FieldId(x.get("field").asLong()),
                        x.get("column").asText(), x.get("node").asInt()));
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
        var values = new java.util.LinkedHashMap<String, Object>();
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
                gate.ensureApproved(gate.approve("test", manifest, plan), manifest, plan, page(manifest));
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

            for (int i = 0; i < tokens.size(); i++) {
                for (var replacement : replacements) {
                    var token = tokens.get(i);
                    if (Objects.equals(replacement, token)) continue;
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
    void aHiddenCursorColumnIsRefused() {
        var ir = read("hidden-cursor");
        assertEquals("access.output.unauthorized", verdict(gate(SqlAccessDialect.POSTGRES, false),
                ExecutionManifest.from(ir), compile(ir, "hidden-cursor")));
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

    private static String verdict(Gate gate, ExecutionManifest manifest, SqlPlan plan) {
        try {
            gate.approve("test", manifest, plan);
            return "approved";
        } catch (RejectedException e) {
            return e.code();
        }
    }

    private static SqlPlan compile(ExecutionIR ir, String shape) {
        return new SqlCompiler(MODEL, new SqlCompilerOptions(shape.equals("optional"))).compile(ir);
    }

    private static Gate gate(SqlAccessDialect dialect, boolean optional) {
        var capabilities = new EnumMap<Guarantee, Level>(Guarantee.class);
        for (var g : Guarantee.values()) capabilities.put(g, Level.VERIFIED);
        var entities = new ArrayList<StorageEntity>();
        for (long id : new long[] {1, 2}) {
            var e = MODEL.getEntity(new EntityId(id));
            entities.add(new StorageEntity(e.entityId(), e.effectiveStorageName(), e.effectiveFields().stream()
                    .map(f -> new StorageColumn(f.id(), f.name(), e.columns().stream()
                            .filter(c -> c.id().equals(f.column().columnId())).findFirst().orElseThrow()
                            .effectiveStorageName()))
                    .toList(), "id"));
        }
        var binding = new StorageBinding(entities,
                List.of(new StorageRelationship(new RelationshipId(7), "id", "customer_id", optional)));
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
            default -> open;
        };
        var rule = switch (shape) {
            case "rule-or" -> AuthorizationPredicate.or(TENANT,
                    AuthorizationPredicate.equal(column("Status"), AuthorizationPredicate.constant("public")));
            case "rule-not" -> AuthorizationPredicate.and(TENANT, AuthorizationPredicate.not(
                    AuthorizationPredicate.equal(column("Amount"), AuthorizationPredicate.constant("5"))));
            default -> TENANT;
        };
        boolean paged = shape.equals("page") || shape.equals("hidden-cursor") || shape.equals("sorted");
        var options = new SemanticQueryOptions(filter,
                paged ? List.of(new SemanticOrderTerm(new FieldId(13), SemanticSortDirection.DESC)) : null,
                paged || shape.equals("offset") ? 10 : null, shape.equals("offset") || shape.equals("sorted") || shape.equals("offset-only") ? 5 : null, null);
        var child = node(2, ExecutionOperation.TRAVERSE, 2, List.of(new FieldId(21)), 7L, List.of(), null, TENANT);
        // "page" requests the order field; "hidden-cursor" orders by it without requesting it.
        var fields = shape.equals("page") ? List.of(new FieldId(11), new FieldId(13)) : List.of(new FieldId(11));
        return ir(node(1, ExecutionOperation.SCAN, 1, fields, null,
                shape.equals("single-table") ? List.of() : List.of(child), options, rule));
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
