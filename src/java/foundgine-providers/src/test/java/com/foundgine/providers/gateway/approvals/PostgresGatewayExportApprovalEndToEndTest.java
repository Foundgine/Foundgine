package com.foundgine.providers.gateway.approvals;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.SemanticSelection;
import com.foundgine.core.semantic.query.SemanticFieldFilter;
import com.foundgine.core.semantic.query.SemanticFilterOperator;
import com.foundgine.core.semantic.query.SemanticQueryOptions;
import com.foundgine.providers.eventstore.schema.EventStoreMigrator;
import com.foundgine.runtime.PlanApproval;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The export approval service over PostgreSQL, as two replicas sharing one database. Opt in by setting
 * {@code FOUNDGINE_TEST_PG_URL} to a {@code jdbc:postgresql://...} URL.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresGatewayExportApprovalEndToEndTest {
    private final Map<String, PlanApproval> plans = new ConcurrentHashMap<>();
    private String url;
    private String schema;
    private PGSimpleDataSource dataSource;

    @BeforeAll
    void setUp() throws Exception {
        url = System.getenv("FOUNDGINE_TEST_PG_URL");
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:postgresql:"),
                "Set FOUNDGINE_TEST_PG_URL to run the Postgres integration tests.");
        schema = "fg_e2e_" + UUID.randomUUID().toString().replace("-", "");
        execute("CREATE SCHEMA " + schema);
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(url);
        dataSource.setCurrentSchema(schema);
        try (var c = dataSource.getConnection(); var s = c.createStatement()) {
            s.execute(EventStoreMigrator.load("005_gateway_export_approvals"));
        }
    }

    @AfterAll
    void tearDown() throws Exception {
        if (schema != null) execute("DROP SCHEMA " + schema + " CASCADE");
    }

    @Test
    void requestApproveAndExecuteAcrossReplicas() throws Exception {
        var first = replica();
        var second = replica();
        first.as("alice");
        var receipt = first.service.request(request());
        second.as("bob");
        assertTrue(second.service.approve(receipt.handle(), receipt.planFingerprint()));

        second.as("alice");
        assertEquals("bob", second.execute(receipt.handle()).orElseThrow().receipt().approvedBy());
        first.as("alice");
        assertTrue(first.execute(receipt.handle()).isEmpty());

        assertEquals(1, second.provider.count.get());
        assertEquals(0, first.provider.count.get());
        assertEquals(List.of("ExportRequested", "ExportApproved", "ExportConsumed", "ExportCompleted"),
                evidence(receipt.exportId()));
    }

    @Test
    void replicasRacingToExecuteRunTheExportOnce() {
        var first = replica();
        var second = replica();
        first.as("alice");
        var receipt = first.service.request(request());
        second.as("bob");
        assertTrue(second.service.approve(receipt.handle(), receipt.planFingerprint()));
        first.as("alice");
        second.as("alice");

        var a = CompletableFuture.supplyAsync(() -> first.execute(receipt.handle()));
        var b = CompletableFuture.supplyAsync(() -> second.execute(receipt.handle()));

        assertNotEquals(a.join().isPresent(), b.join().isPresent());
        assertEquals(1, first.provider.count.get() + second.provider.count.get());
    }

    @Test
    void aRevocationOnOneReplicaStopsTheOther() throws Exception {
        var first = replica();
        var second = replica();
        first.as("alice");
        var receipt = first.service.request(request());
        second.as("bob");
        assertTrue(second.service.approve(receipt.handle(), receipt.planFingerprint()));
        second.as("bob");
        assertTrue(second.service.revoke(receipt.handle()));

        first.as("alice");
        assertTrue(first.execute(receipt.handle()).isEmpty());
        assertEquals(0, first.provider.count.get());
        assertEquals(List.of("ExportRequested", "ExportApproved", "ExportRevoked"), evidence(receipt.exportId()));
    }

    @Test
    void aSerializedFilteredPlanRunsOnAnotherReplica() {
        var result = exportThroughSerializer(plan -> plan);

        assertTrue(result.execution().join().isPresent());
        assertEquals(1, result.executor().provider.count.get());
        assertOnlyHashesStored();
    }

    /** The approval is consumed before execution, so a serializer that loses information burns it. */
    @Test
    void aSerializerThatLosesPartOfThePlanCannotRunTheExport() throws Exception {
        List<UnaryOperator<SemanticQueryOptions>> faults = List.of(
                o -> new SemanticQueryOptions(null, List.of(), o.limit(), null, null),
                o -> new SemanticQueryOptions(new SemanticFieldFilter(
                        FieldId.create("Customer", "Name"), SemanticFilterOperator.EQ, "Bob"),
                        List.of(), o.limit(), null, null),
                o -> new SemanticQueryOptions(o.filter(), List.of(), 1000, null, null));

        for (var fault : faults) {
            var result = exportThroughSerializer(options -> fault.apply(options));

            var failure = assertThrows(CompletionException.class, () -> result.execution().join());
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertEquals(0, result.executor().provider.count.get());
            assertEquals(List.of("ExportRequested", "ExportApproved", "ExportConsumed", "ExportFailed"),
                    evidence(result.exportId()));
        }
    }

    private record Attempt(GatewayExportApprovalTest.Harness executor, String exportId,
            CompletableFuture<java.util.Optional<com.foundgine.core.execution.ExecutionResult>> execution) {}

    private Attempt exportThroughSerializer(UnaryOperator<SemanticQueryOptions> onDecode) {
        var first = replica(new JsonPlans(options -> options));
        var second = replica(new JsonPlans(onDecode));
        var request = new SemanticRequest(EntityId.create("Customer"),
                List.of(new SemanticSelection(FieldId.create("Customer", "Name"), null, List.of())),
                new SemanticQueryOptions(new SemanticFieldFilter(FieldId.create("Customer", "Name"),
                        SemanticFilterOperator.EQ, "Alice"), List.of(), 10, null, null),
                null);
        first.as("alice");
        var receipt = first.service.request(request);
        first.as("bob");
        assertTrue(first.service.approve(receipt.handle(), receipt.planFingerprint()));
        second.as("alice");
        return new Attempt(second, receipt.exportId(), CompletableFuture.supplyAsync(
                () -> second.execute(receipt.handle())));
    }

    private GatewayExportApprovalTest.Harness replica(FoundgineGatewayExportPlanCodec plansCodec) {
        var codec = new EncryptingFoundgineGatewayExportPlanCodec(plansCodec, new Key());
        return new GatewayExportApprovalTest.Harness(null,
                new PostgresFoundgineGatewayExportApprovalStore(dataSource, codec));
    }

    private GatewayExportApprovalTest.Harness replica() {
        var codec = new EncryptingFoundgineGatewayExportPlanCodec(new SharedPlans(), new Key());
        return new GatewayExportApprovalTest.Harness(null,
                new PostgresFoundgineGatewayExportApprovalStore(dataSource, codec));
    }

    private static SemanticRequest request() {
        return new SemanticRequest(EntityId.create("Customer"),
                List.of(new SemanticSelection(FieldId.create("Customer", "Name"), null, List.of())), null, null);
    }

    private void execute(String sql) throws SQLException {
        try (var c = DriverManager.getConnection(url); var s = c.createStatement()) {
            s.execute(sql);
        }
    }

    /** The filter value is in the plan fingerprint; it must not reach an unencrypted column. */
    private void assertOnlyHashesStored() {
        for (var table : List.of("foundgine_gateway_export_approvals", "foundgine_gateway_export_evidence")) {
            try (var c = dataSource.getConnection(); var s = c.createStatement(); var rows = s.executeQuery(
                    "SELECT plan_fingerprint, row_to_json(t)::text FROM " + table
                            + " t WHERE plan_fingerprint <> ''")) {
                assertTrue(rows.next());
                do {
                    assertTrue(rows.getString(1).matches("[0-9A-F]{64}"), table);
                    assertFalse(rows.getString(2).contains("Alice"), table);
                } while (rows.next());
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }
    }

    private List<String> evidence(String exportId) throws SQLException {
        try (var c = dataSource.getConnection(); var p = c.prepareStatement(
                "SELECT event_type FROM foundgine_gateway_export_evidence WHERE export_id=? ORDER BY occurred_at")) {
            p.setString(1, exportId);
            var types = new ArrayList<String>();
            try (var rows = p.executeQuery()) {
                while (rows.next()) types.add(rows.getString(1));
            }
            return types;
        }
    }

    /** Test double for the host serializer: keeps plans in memory, visible to both replicas. */
    private final class SharedPlans implements FoundgineGatewayExportPlanCodec {
        @Override public String encodePlan(PlanApproval plan) {
            var key = UUID.randomUUID().toString();
            plans.put(key, plan);
            return key;
        }

        @Override public PlanApproval decodePlan(String payload) {
            return plans.get(payload);
        }
    }

    private static final class Key implements FoundgineGatewayApprovalKeyProvider {
        @Override public String currentKeyId() { return "test"; }
        @Override public byte[] key(String keyId) { return new byte[32]; }
    }
}
