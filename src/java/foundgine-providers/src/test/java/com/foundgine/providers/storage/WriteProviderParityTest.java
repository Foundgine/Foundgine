package com.foundgine.providers.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.*;
import com.foundgine.core.semantic.metadata.*;
import com.foundgine.core.semantic.mutation.*;
import com.foundgine.core.semantic.planning.mutation.*;
import com.foundgine.core.semantic.query.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.providers.storage.inmemory.*;
import com.foundgine.providers.storage.sql.mutation.*;
import com.foundgine.providers.storage.sql.mutation.postgres.PostgresBatchedMutationExecutionProvider;
import com.foundgine.runtime.FoundgineMutationEngine;
import com.foundgine.runtime.SemanticMutationRequest;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.*;

/**
 * The same writes, by tenant 7, against every write provider. Row 2 belongs to tenant 8 and row 3 to nobody. The
 * in-memory and batched PostgreSQL providers run through the mutation engine. The sequential SQL provider is not a batch
 * provider, so it is called directly.
 */
class WriteProviderParityTest {
    private static final EntityId CUSTOMER = new EntityId(1);
    private static final FieldId ID = new FieldId(1);
    private static final FieldId TENANT = new FieldId(2);
    private static final FieldId BALANCE = new FieldId(3);
    private static final ExecutionContext CALLER = new ExecutionContext(Map.of("context.TenantId", 7));
    private static final SemanticFilterExpression ALL_TENS = eq(BALANCE, 10);
    private static final String[] SEED_ROWS = {"(1,7,10)", "(2,8,10)", "(3,NULL,10)", "(4,7,99)"};

    private record Op(SemanticMutationKind kind, SemanticFilterExpression filter, List<FieldId> conflicts,
            Map<FieldId, Object> values) {}

    private record Scenario(String name, List<Op> ops) {}

    private static SemanticFilterExpression eq(FieldId field, Object value) {
        return new SemanticFieldFilter(field, SemanticFilterOperator.EQ, value);
    }

    private static Map<FieldId, Object> values(Object... pairs) {
        var map = new LinkedHashMap<FieldId, Object>();
        for (int i = 0; i < pairs.length; i += 2) map.put((FieldId) pairs[i], pairs[i + 1]);
        return map;
    }

    private static Op update(SemanticFilterExpression filter, Object... pairs) {
        return new Op(SemanticMutationKind.UPDATE, filter, List.of(), values(pairs));
    }

    private static Op delete(SemanticFilterExpression filter) {
        return new Op(SemanticMutationKind.DELETE, filter, List.of(), values());
    }

    private static Op create(int id, int tenant, int balance) {
        return new Op(SemanticMutationKind.CREATE, null, List.of(), values(ID, id, TENANT, tenant, BALANCE, balance));
    }

    private static Op upsert(int id, int balance) {
        return new Op(SemanticMutationKind.UPSERT, null, List.of(ID), values(ID, id, TENANT, 7, BALANCE, balance));
    }

    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("update own rows", List.of(update(ALL_TENS, BALANCE, 20))),
            new Scenario("delete own rows", List.of(delete(ALL_TENS))),
            new Scenario("delete another tenant's row", List.of(delete(eq(ID, 2)))),
            new Scenario("delete ownerless row", List.of(delete(eq(ID, 3)))),
            new Scenario("create own row", List.of(create(5, 7, 1))),
            new Scenario("create for another tenant", List.of(create(5, 8, 1))),
            new Scenario("move row to another tenant", List.of(update(ALL_TENS, TENANT, 8))),
            new Scenario("upsert new row", List.of(upsert(5, 1))),
            new Scenario("upsert own row", List.of(upsert(1, 11))),
            new Scenario("upsert own row unchanged", List.of(upsert(1, 10))),
            new Scenario("upsert another tenant's row", List.of(upsert(2, 1))),
            new Scenario("upsert ownerless row", List.of(upsert(3, 1))),
            new Scenario("upsert with nothing to update", List.of(new Op(SemanticMutationKind.UPSERT, null,
                    List.of(ID, TENANT), values(ID, 1, TENANT, 7)))),
            new Scenario("duplicate key", List.of(create(2, 7, 1))),
            new Scenario("batch with a failing second write", List.of(create(5, 7, 1), create(1, 7, 1))),
            new Scenario("batch of two writes", List.of(create(5, 7, 1), update(eq(ID, 4), BALANCE, 1))));

    @Test
    void theInMemoryProviderRunsThroughTheEngine() throws Exception {
        assertEquals("[1] 1,7,20;2,8,10;3,null,10;4,7,99", inMemory(SCENARIOS.get(0)));
    }

    @Test
    void sqliteMatchesTheInMemoryProvider() throws Exception {
        Assumptions.assumeTrue(present("org.sqlite.JDBC"), "no SQLite JDBC driver");
        var mismatches = new ArrayList<String>();
        for (var scenario : SCENARIOS) {
            try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                seed(connection);
                compare(mismatches, scenario.name(), inMemory(scenario), sequential(connection, scenario));
            }
        }
        assertEquals(List.of(), mismatches);
    }

    @Test
    void postgresMatchesTheInMemoryProvider() throws Exception {
        var url = jdbcUrl();
        Assumptions.assumeTrue(url != null, "no PostgreSQL connection is configured");
        try (var connection = DriverManager.getConnection(url);
                var admin = connection.createStatement()) {
            // A schema of its own, so that no existing table is touched.
            var scratch = "write_parity_" + UUID.randomUUID().toString().replace("-", "");
            admin.execute("CREATE SCHEMA " + scratch);
            admin.execute("SET search_path TO " + scratch);
            try {
                var mismatches = new ArrayList<String>();
                for (var scenario : SCENARIOS) {
                    seed(connection);
                    compare(mismatches, "sequential: " + scenario.name(), inMemory(scenario), sequential(connection, scenario));
                    seed(connection);
                    var engine = engine(new PostgresBatchedMutationExecutionProvider(connection, metadata()));
                    compare(mismatches, "batched: " + scenario.name(), inMemory(scenario),
                            outcome(() -> run(engine, scenario), () -> table(connection)));
                }
                assertEquals(List.of(), mismatches);
            } finally {
                if (!connection.getAutoCommit()) connection.rollback();
                admin.execute("DROP SCHEMA " + scratch + " CASCADE");
            }
        }
    }

    private static FoundgineMutationEngine engine(IMutationBatchExecutionProvider provider) {
        var model = new SemanticModelBuilder()
                .entity(CUSTOMER, "Customer", e -> e.identity(ID, "Id")
                        .field(TENANT, "TenantId", Integer.class)
                        .field(BALANCE, "Balance", Integer.class))
                .build();
        return new FoundgineMutationEngine(schema(), policy(), provider, model, null, null, null, null);
    }

    private static void compare(List<String> mismatches, String name, String expected, String actual) {
        if (!expected.equals(actual)) mismatches.add(name + ": in-memory " + expected + ", SQL " + actual);
    }

    private static boolean present(String type) {
        try {
            Class.forName(type);
            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }

    private interface Write {
        MutationBatchResult apply() throws Exception;
    }

    private interface Read {
        String table() throws Exception;
    }

    /** Affected rows (or that the write was refused), then the table afterwards. */
    private static String outcome(Write write, Read read) throws Exception {
        String result;
        try {
            result = write.apply().results().stream().map(r -> Integer.toString(r.affectedRows())).toList().toString();
        } catch (RuntimeException refused) {
            result = "refused";
        }
        return result + " " + read.table();
    }

    private static String inMemory(Scenario scenario) throws Exception {
        var data = new InMemoryDataSet();
        for (var row : new Integer[][] {{1, 7, 10}, {2, 8, 10}, {3, null, 10}, {4, 7, 99}})
            data.add(new InMemoryRow(CUSTOMER, values(ID, row[0], TENANT, row[1], BALANCE, row[2])));
        var engine = engine(new InMemoryMutationExecutionProvider(metadata(), data));
        return outcome(() -> run(engine, scenario), () -> String.join(";", data.get(CUSTOMER).stream()
                .map(r -> r.values().get(ID) + "," + r.values().get(TENANT) + "," + r.values().get(BALANCE))
                .sorted()
                .toList()));
    }

    private static String sequential(Connection connection, Scenario scenario) throws Exception {
        var provider = new SqlMutationExecutionProvider(connection, metadata());
        return outcome(() -> {
            var plan = new SemanticMutationPlanner().plan(graph(scenario));
            var ir = new SemanticMutationExecutionLowerer(schema())
                    .lower(new MutationAuthorizer(schema(), policy()).authorize(plan));
            return provider.executeBatch(ir, CALLER);
        }, () -> table(connection));
    }

    private static MutationBatchResult run(FoundgineMutationEngine engine, Scenario scenario) throws Exception {
        return engine.executeAsync(new SemanticMutationRequest(graph(scenario)), CALLER, null)
                .toCompletableFuture().get().result();
    }

    private static SemanticMutationOperationGraph graph(Scenario scenario) {
        return new SemanticMutationOperationGraph(scenario.ops().stream()
                .map(op -> new SemanticMutationOperation(CUSTOMER, op.kind(),
                        op.values().entrySet().stream()
                                .map(e -> new SemanticMutationField(e.getKey(), e.getValue()))
                                .toList(),
                        op.filter(), op.conflicts(),
                        op.kind() == SemanticMutationKind.DELETE ? List.of() : List.of(ID),
                        List.of(), List.of()))
                .toList());
    }

    private static void seed(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS \"Customer\"");
            statement.execute("CREATE TABLE \"Customer\" (\"Id\" INT PRIMARY KEY, \"TenantId\" INTEGER,"
                    + " \"Balance\" INTEGER, UNIQUE (\"Id\", \"TenantId\"))");
            statement.execute("INSERT INTO \"Customer\" VALUES " + String.join(",", SEED_ROWS));
        }
    }

    private static String table(Connection connection) throws SQLException {
        var rows = new ArrayList<String>();
        try (var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT \"Id\", \"TenantId\", \"Balance\" FROM \"Customer\"")) {
            while (result.next())
                rows.add(result.getObject(1) + "," + result.getObject(2) + "," + result.getObject(3));
        }
        Collections.sort(rows);
        return String.join(";", rows);
    }

    private static String jdbcUrl() {
        String configured = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        if (configured == null || configured.isBlank())
            configured = System.getenv("FOUNDGINE_POSTGRES_CONNECTION_STRING");
        if (configured == null || configured.isBlank()) return null;
        if (configured.startsWith("jdbc:")) return configured;

        Map<String, String> parts = new HashMap<>();
        for (String item : configured.split(";")) {
            int eq = item.indexOf('=');
            if (eq > 0)
                parts.put(
                        item.substring(0, eq).trim().toLowerCase(Locale.ROOT),
                        item.substring(eq + 1).trim());
        }
        String host = parts.getOrDefault("host", "localhost");
        String port = parts.getOrDefault("port", "5432");
        String db = parts.getOrDefault("database", "postgres");
        String user = parts.getOrDefault("username", parts.getOrDefault("user", "postgres"));
        String password = parts.getOrDefault("password", "");
        return "jdbc:postgresql://"
                + host
                + ":"
                + port
                + "/"
                + db
                + "?user="
                + java.net.URLEncoder.encode(user, java.nio.charset.StandardCharsets.UTF_8)
                + "&password="
                + java.net.URLEncoder.encode(password, java.nio.charset.StandardCharsets.UTF_8);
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
