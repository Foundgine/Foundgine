package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.resolution.CandidateEvidenceKind;
import com.foundgine.core.semantic.resolution.RetrievalCandidate;
import com.foundgine.core.semantic.resolution.RetrievalStrategy;
import com.foundgine.core.semantic.resolution.SemanticRetrievalRequest;
import com.foundgine.providers.storage.sql.retrieval.PostgresRetrievalCandidateSource;
import com.foundgine.providers.storage.sql.retrieval.PostgresRetrievalOptions;
import com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Java counterpart of C# SupplyChainGraphSimilarityRetrievalTests, against a real Apache AGE
 * database. Opt in with FOUNDGINE_POSTGRES_AGE=1 and FOUNDGINE_JDBC_URL / _USER / _PASSWORD.
 *
 * <p>AGE does not let one name label both vertices and edges, so the order vertex uses its storage
 * name, "purchase_orders", while the edge keeps the relationship name, "purchaseOrders".
 */
@EnabledIfEnvironmentVariable(named = "FOUNDGINE_POSTGRES_AGE", matches = "1")
final class SupplyChainGraphSimilarityRetrievalParityTest {

    @BeforeAll
    static void seedGraph() throws SQLException {
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION IF NOT EXISTS age");
            statement.execute("LOAD 'age'");
            statement.execute("SET search_path = ag_catalog, \"$user\", public");
            statement.execute(
                    "SELECT drop_graph('foundgine', true) "
                            + "WHERE EXISTS (SELECT 1 FROM ag_graph WHERE name = 'foundgine')");
            statement.execute("SELECT create_graph('foundgine')");
            statement.execute(
                    """
                    SELECT * FROM cypher('foundgine', $$
                        CREATE (a:suppliers {id: '1'})
                        CREATE (b:suppliers {id: '2'})
                        CREATE (c:suppliers {id: '3'})
                        CREATE (d:suppliers {id: '4'})
                        CREATE (po:purchase_orders {id: 'shared-po'})
                        CREATE (a)-[:purchaseOrders]->(po)
                        CREATE (b)-[:purchaseOrders]->(po)
                    $$) AS (v agtype)
                    """);
        }
    }

    @Test
    void finds_suppliers_sharing_a_purchase_order_neighbor() {
        var result = retrieve(dataSource(), "1");

        assertEquals(List.of("2"), result.stream().map(RetrievalCandidate::recordId).toList());
        assertEquals(CandidateEvidenceKind.GRAPH_SIMILARITY, result.get(0).evidenceKind());
    }

    @Test
    void returns_no_candidates_for_an_isolated_supplier() {
        assertTrue(retrieve(dataSource(), "4").isEmpty());
    }

    @Test
    void treats_a_hostile_reference_identity_as_a_value() {
        assertTrue(retrieve(dataSource(), "1\"} $$ $foundgine_cypher$ '; DROP TABLE x; -- \\ \n")
                .isEmpty());
        assertEquals(1, retrieve(dataSource(), "1").size());
    }

    @Test
    void leaves_a_pooled_connection_as_it_found_it() throws SQLException {
        try (Connection connection = dataSource().getConnection()) {
            String before = searchPath(connection);

            assertEquals(1, retrieve(pooled(connection), "1").size());

            assertTrue(connection.getAutoCommit());
            assertEquals(before, searchPath(connection));
        }
    }

    @Test
    void keeps_a_callers_open_transaction() throws SQLException {
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            String before = searchPath(connection);
            connection.setAutoCommit(false);
            statement.execute("CREATE TEMP TABLE caller_work (id int) ON COMMIT DROP");
            statement.execute("INSERT INTO caller_work VALUES (1)");

            assertEquals(1, retrieve(pooled(connection), "1").size());

            assertFalse(connection.getAutoCommit());
            assertEquals(before, searchPath(connection));
            try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM caller_work")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            connection.rollback();
        }
    }

    private static List<RetrievalCandidate> retrieve(DataSource dataSource, String reference) {
        var source = new PostgresRetrievalCandidateSource(
                dataSource,
                SupplyChainSemanticModel.Metadata,
                new PostgresRetrievalOptions(true, true, false, true, "english", "foundgine"));
        return source.retrieve(new SemanticRetrievalRequest(
                SupplyChainSemanticModel.SUPPLIER,
                null,
                "similar suppliers",
                RetrievalStrategy.GRAPH_SIMILARITY,
                5,
                null,
                SupplyChainSemanticModel.relationship("Supplier", "purchaseOrders"),
                reference));
    }

    private static PGSimpleDataSource dataSource() {
        var dataSource = new PGSimpleDataSource();
        dataSource.setUrl(required("FOUNDGINE_JDBC_URL"));
        dataSource.setUser(required("FOUNDGINE_JDBC_USER"));
        dataSource.setPassword(required("FOUNDGINE_JDBC_PASSWORD"));
        return dataSource;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException(name + " is required when FOUNDGINE_POSTGRES_AGE=1.");
        return value;
    }

    /** Hands out one shared connection and ignores close(), like a pool that resets nothing. */
    private static DataSource pooled(Connection connection) {
        Connection kept = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("close")) return null;
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                });
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> kept);
    }

    private static String searchPath(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SHOW search_path")) {
            result.next();
            return result.getString(1);
        }
    }
}
