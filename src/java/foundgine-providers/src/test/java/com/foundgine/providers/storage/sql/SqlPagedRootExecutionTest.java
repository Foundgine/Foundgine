package com.foundgine.providers.storage.sql;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.planning.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.providers.storage.sql.security.SqlAccessInspector;
import com.foundgine.providers.storage.sql.security.SqlAccessInspector.SqlAccessDialect;
import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pages run against a database with uneven data. The expected roots and row counts are worked out here from the
 * data, not from the SQL.
 */
class SqlPagedRootExecutionTest {
    // Entities: 1 customer, 2 order, 3 item (of an order), 4 note (of a customer), 5 profile (one per customer).
    // Relationship n leads to entity n + 1.
    private static final Metadata MODEL = new Metadata();
    private static final AuthorizationPredicate TENANT = AuthorizationPredicate.equal(
            AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("row"), "TenantId"),
            AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("context"), "TenantId"));

    private record Row(int id, int tenant, int parent, String status) {}

    private final Map<Integer, List<Row>> data = new HashMap<>();

    private record Shape(String name, List<Integer> children, boolean nested) {}

    private static final List<Shape> SHAPES = List.of(
            new Shape("one collection", List.of(2), false),
            new Shape("nested collection", List.of(2), true),
            new Shape("two collections", List.of(2, 4), true),
            new Shape("to-one child", List.of(5), false),
            new Shape("to-one beside a collection", List.of(5, 2), false));

    private enum Sort { KEY, STATUS_DESC, ORDER_COUNT_DESC }

    @Test
    void walkingThePagesReturnsEveryRootOnceWithAllItsRows() throws Exception {
        for (int seed = 1; seed <= 4; seed++) {
            try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                seed(connection, seed);
                for (var shape : SHAPES)
                    for (boolean optional : new boolean[] {false, true})
                        for (var sort : Sort.values()) {
                            var expected = expected(shape, optional, sort);
                            for (int size : new int[] {1, 2, 3, 7, 100})
                                walk(connection, shape, optional, sort, size, expected,
                                        "seed " + seed + ", " + shape.name() + ", optional " + optional + ", " + sort
                                                + ", size " + size);
                            for (int offset : new int[] {0, 2, 50})
                                skip(connection, shape, optional, sort, offset, expected);
                        }
            }
        }
    }

    @Test
    void aPageWithACollectionCannotBeSortedByARelatedField() {
        var order = List.of(new SemanticOrderTerm(
                new FieldId(53), SemanticSortDirection.ASC, List.of(new RelationshipId(4)),
                SemanticOrderAggregate.NONE));
        var shape = new Shape("to-one beside a collection", List.of(5, 2), false);

        assertThrows(UnsupportedOperationException.class,
                () -> compile(shape, false, order, 2, null, null));
    }

    @Test
    void theRowCapRefusesAnOversizedResultButNotTheLookaheadRoot() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            seed(connection, 1);
            var plan = compile(SHAPES.get(2), true, List.of(), 3, null, null);
            var page = run(connection, plan, 3, null);
            int rows = page.rows().size();
            var values = new HashMap<String, Object>(
                    Map.of("context.TenantId", 7, ExecutionContextKeys.PAGINATION_LIMIT, 3));
            var provider = new SqlExecutionProvider(connection);

            var capped = provider.withMaxRows(rows)
                    .executeAsync(plan, new ExecutionContext(values), CancellationToken.NONE)
                    .toCompletableFuture().join();
            assertEquals(rows, capped.rows().size());
            assertTrue(capped.pageInfo().hasNextPage());

            var refused = provider.withMaxRows(rows - 1)
                    .executeAsync(plan, new ExecutionContext(values), CancellationToken.NONE)
                    .toCompletableFuture();
            var failure = assertThrows(java.util.concurrent.CompletionException.class, refused::join);
            assertTrue(failure.getCause().getMessage().startsWith("sql.rows.limit"));
        }
    }

    @Test
    void theRowCapAlsoAppliesToAnUnpagedQuery() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            seed(connection, 1);
            var plan = compile(SHAPES.get(2), true, List.of(), null, null, null);
            var context = new ExecutionContext(new HashMap<String, Object>(Map.of("context.TenantId", 7)));
            var provider = new SqlExecutionProvider(connection);
            int rows = provider.executeAsync(plan, context, CancellationToken.NONE)
                    .toCompletableFuture().join().rows().size();
            assertTrue(rows > 1);

            var atCap = provider.withMaxRows(rows)
                    .executeAsync(plan, context, CancellationToken.NONE).toCompletableFuture().join();
            assertEquals(rows, atCap.rows().size());
            assertNull(atCap.pageInfo());

            var refused = provider.withMaxRows(rows - 1)
                    .executeAsync(plan, context, CancellationToken.NONE).toCompletableFuture();
            var failure = assertThrows(java.util.concurrent.CompletionException.class, refused::join);
            assertTrue(failure.getCause().getMessage().startsWith("sql.rows.limit"));
        }
    }

    @Test
    void anOffsetWithoutALimitSkipsRoots() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            seed(connection, 1);
            var plan = compile(SHAPES.get(0), false, order(Sort.KEY), null, 2, null);
            assertFalse(plan.commandText().contains("LIMIT -1"));
            assertInspectable(plan);
            var values = new HashMap<String, Object>(
                    Map.of("context.TenantId", 7, ExecutionContextKeys.PAGINATION_OFFSET, 2));
            var result = new SqlExecutionProvider(connection)
                    .executeAsync(plan, new ExecutionContext(values), CancellationToken.NONE)
                    .toCompletableFuture().join();
            var expected = expected(SHAPES.get(0), false, Sort.KEY).keySet().stream().skip(2).toList();
            assertEquals(new HashSet<>(expected), roots(result).keySet());
        }
    }

    private void walk(Connection connection, Shape shape, boolean optional, Sort sort, int size,
            LinkedHashMap<Integer, Integer> expected, String label) {
        var seen = new LinkedHashMap<Integer, Integer>();
        String after = null;
        for (int page = 0; page <= expected.size(); page++) {
            var plan = compile(shape, optional, order(sort), size, null, after);
            if (after == null) assertInspectable(plan);
            var result = run(connection, plan, size, null);
            var roots = roots(result);
            assertTrue(roots.size() <= size, label);
            for (var root : roots.keySet()) assertFalse(seen.containsKey(root), label + ": repeated " + root);
            seen.putAll(roots);
            assertEquals(seen.size() < expected.size(), result.pageInfo().hasNextPage(), label);
            if (!result.pageInfo().hasNextPage()) break;
            after = result.pageInfo().endCursor();
        }
        assertEquals(new ArrayList<>(expected.keySet()), new ArrayList<>(seen.keySet()), label);
        assertEquals(expected, seen, label);
    }

    private void skip(Connection connection, Shape shape, boolean optional, Sort sort, int offset,
            LinkedHashMap<Integer, Integer> expected) {
        // An offset page has no key added to its sort, so the caller has to ask for a total one.
        var order = new ArrayList<>(order(sort));
        order.add(new SemanticOrderTerm(new FieldId(11), SemanticSortDirection.ASC));
        var plan = compile(shape, optional, order, 3, offset, null);
        assertInspectable(plan);
        var keys = expected.keySet().stream().skip(offset).limit(3).toList();

        var roots = roots(run(connection, plan, 3, offset));

        assertEquals(new HashSet<>(keys), roots.keySet(), shape.name() + ", " + sort + ", offset " + offset);
        keys.forEach(x -> assertEquals(expected.get(x), roots.get(x)));
    }

    private static void assertInspectable(SqlPlan plan) {
        var inspection = new SqlAccessInspector(MODEL, SqlAccessDialect.SQLITE).inspect(plan);
        assertNull(inspection.reason(), plan.commandText());
    }

    // Root id to number of rows, in the order the roots arrive.
    private static LinkedHashMap<Integer, Integer> roots(ExecutionResult result) {
        var roots = new LinkedHashMap<Integer, Integer>();
        for (var row : result.rows())
            roots.merge(((Number) row.values().get("__fg_1_Id")).intValue(), 1, Integer::sum);
        return roots;
    }

    private static ExecutionResult run(Connection connection, SqlPlan plan, int limit, Integer offset) {
        var values = new HashMap<String, Object>();
        values.put("context.TenantId", 7);
        values.put(ExecutionContextKeys.PAGINATION_LIMIT, limit);
        if (offset != null) values.put(ExecutionContextKeys.PAGINATION_OFFSET, offset);
        return new SqlExecutionProvider(connection)
                .executeAsync(plan, new ExecutionContext(values), CancellationToken.NONE)
                .toCompletableFuture()
                .join();
    }

    private static List<SemanticOrderTerm> order(Sort sort) {
        return switch (sort) {
            case KEY -> List.of();
            case STATUS_DESC -> List.of(new SemanticOrderTerm(new FieldId(13), SemanticSortDirection.DESC));
            case ORDER_COUNT_DESC -> List.of(new SemanticOrderTerm(new FieldId(21), SemanticSortDirection.DESC,
                    List.of(new RelationshipId(1)), SemanticOrderAggregate.COUNT));
        };
    }

    private static SqlPlan compile(Shape shape, boolean optional, List<SemanticOrderTerm> order, Integer limit,
            Integer offset, String after) {
        var options = new SemanticQueryOptions(null, order, limit, offset, after,
                List.of(new RelatedRowAuthorization(new RelationshipId(1), TENANT),
                        new RelatedRowAuthorization(new RelationshipId(4), TENANT)));
        var children = new ArrayList<ExecutionIRNode>();
        int id = 2;
        for (int entity : shape.children()) {
            var nested = shape.nested() && entity == 2
                    ? List.of(node(9, 3, 2L, List.of(), null))
                    : List.<ExecutionIRNode>of();
            children.add(node(id++, entity, (long) entity - 1, nested, null));
        }
        var ir = new ExecutionIR(node(1, 1, null, children, options), List.of(),
                new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));
        return new SqlCompiler(MODEL, new SqlCompilerOptions(optional)).compile(ir);
    }

    private static ExecutionIRNode node(int id, int entity, Long relationship, List<ExecutionIRNode> children,
            SemanticQueryOptions options) {
        var fields = entity == 1 ? List.of(new FieldId(11)) : List.of(new FieldId(entity * 10L + 1));
        return new ExecutionIRNode(id, relationship == null ? ExecutionOperation.SCAN : ExecutionOperation.TRAVERSE,
                new EntityId(entity), fields, relationship == null ? null : new RelationshipId(relationship), null,
                children, options, TENANT, null);
    }

    // What a caller in tenant 7 should get: root id to number of joined rows, in page order.
    private LinkedHashMap<Integer, Integer> expected(Shape shape, boolean optional, Sort sort) {
        var rows = new HashMap<Integer, Integer>();
        var roots = new ArrayList<Row>();
        for (var customer : data.get(1)) {
            if (customer.tenant() != 7) continue;
            int count = 1;
            for (int entity : shape.children()) {
                int matches = 0;
                for (var child : visible(entity, customer.id())) {
                    int below = 1;
                    if (shape.nested() && entity == 2) {
                        below = visible(3, child.id()).size();
                        if (optional) below = Math.max(below, 1);
                    }
                    matches += below;
                }
                count *= optional ? Math.max(matches, 1) : matches;
            }
            if (count == 0) continue;
            rows.put(customer.id(), count);
            roots.add(customer);
        }
        Comparator<Row> order = switch (sort) {
            case KEY -> Comparator.comparingInt(Row::id);
            case STATUS_DESC -> Comparator.comparing(Row::status, Comparator.reverseOrder()).thenComparingInt(Row::id);
            case ORDER_COUNT_DESC -> Comparator.<Row>comparingInt(x -> visible(2, x.id()).size()).reversed()
                    .thenComparingInt(Row::id);
        };
        roots.sort(order);
        var result = new LinkedHashMap<Integer, Integer>();
        roots.forEach(x -> result.put(x.id(), rows.get(x.id())));
        return result;
    }

    // A profile is found through the customer's key column, which holds the customer's own number.
    private List<Row> visible(int entity, int parent) {
        return data.get(entity).stream().filter(x -> x.parent() == parent && x.tenant() == 7).toList();
    }

    private void seed(Connection connection, int seed) throws SQLException {
        var random = new Random(seed);
        data.clear();
        for (int entity = 1; entity <= 5; entity++) data.put(entity, new ArrayList<>());
        for (int customer = 1; customer <= 25; customer++) {
            data.get(1).add(new Row(customer, tenant(random), 0, "abc".substring(random.nextInt(3)).substring(0, 1)));
            if (random.nextInt(5) > 0) data.get(5).add(new Row(customer, tenant(random), customer, "p"));
            for (int i = random.nextInt(4); i > 0; i--) {
                int order = data.get(2).size() + 1;
                data.get(2).add(new Row(order, tenant(random), customer, "o"));
                for (int j = random.nextInt(3); j > 0; j--)
                    data.get(3).add(new Row(data.get(3).size() + 1, tenant(random), order, "i"));
            }
            for (int i = random.nextInt(3); i > 0; i--)
                data.get(4).add(new Row(data.get(4).size() + 1, tenant(random), customer, "n"));
        }

        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customer (id INTEGER PRIMARY KEY, tenant_id INTEGER, parent_id INTEGER,"
                    + " status TEXT, profile_id INTEGER)");
            for (var table : List.of("orders", "item", "note", "profile"))
                statement.execute("CREATE TABLE " + table
                        + " (id INTEGER PRIMARY KEY, tenant_id INTEGER, parent_id INTEGER, status TEXT)");
            var tables = List.of("customer", "orders", "item", "note", "profile");
            for (int entity = 1; entity <= 5; entity++)
                for (var row : data.get(entity))
                    statement.execute("INSERT INTO " + tables.get(entity - 1) + " VALUES (" + row.id() + ", "
                            + row.tenant() + ", " + row.parent() + ", '" + row.status() + "'"
                            + (entity == 1 ? ", " + row.id() : "") + ")");
        }
    }

    private static int tenant(Random random) {
        return random.nextInt(4) == 0 ? 8 : 7;
    }

    private static final class Metadata implements IMetadataProvider {
        private final Map<Long, EntityMetadata> entities = new HashMap<>();

        Metadata() {
            var tables = List.of("customer", "orders", "item", "note", "profile");
            for (long id = 1; id <= 5; id++) entities.put(id, entity(id, tables.get((int) id - 1)));
        }

        // Columns 1 id, 2 tenant, 3 status, 4 parent, 5 the customer's profile.
        private static EntityMetadata entity(long id, String table) {
            var entity = new EntityId(id);
            var names = List.of("id", "tenant_id", "status", "parent_id", "profile_id");
            var columns = new ArrayList<ColumnMetadata>();
            var fields = new ArrayList<FieldMetadata>();
            for (int i = 1; i <= (id == 1 ? 5 : 4); i++) {
                var name = i == 1 ? "Id" : i == 2 ? "TenantId" : names.get(i - 1);
                columns.add(new ColumnMetadata(new ColumnId(id * 10 + i), name, names.get(i - 1)));
                fields.add(new FieldMetadata(new FieldId(id * 10 + i), name, i == 3 ? String.class : Integer.class,
                        new ColumnReference(entity, new ColumnId(id * 10 + i))));
            }
            return new EntityMetadata(entity, table, columns, table, fields,
                    new ColumnReference(entity, new ColumnId(id * 10 + 1)), null, false, null, null);
        }

        public EntityMetadata getEntity(EntityId id) {
            return entities.get(id.value());
        }

        public RelationshipMetadata getRelationship(RelationshipId id) {
            // 1 customer.orders, 2 order.items, 3 customer.notes, 4 customer.profile
            long source = id.value() == 2 ? 2 : 1;
            long target = id.value() + 1;
            long sourceColumn = id.value() == 4 ? 15 : source * 10 + 1;
            long targetColumn = target * 10 + (id.value() == 4 ? 1 : 4);
            return new RelationshipMetadata(id, new EntityId(source), new EntityId(target), "R" + id.value(),
                    new ColumnReference(new EntityId(source), new ColumnId(sourceColumn)),
                    new ColumnReference(new EntityId(target), new ColumnId(targetColumn)));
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
