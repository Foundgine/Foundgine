package com.foundgine.providers.gateway.approvals;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.providers.eventstore.schema.EventStoreMigrator;
import com.foundgine.runtime.PlanApproval;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Real-PostgreSQL tests for {@link PostgresFoundgineGatewayExportApprovalStore}. Opt in by setting
 * {@code FOUNDGINE_TEST_PG_URL} to a {@code jdbc:postgresql://...} URL; otherwise every test is skipped. The suite
 * creates its own schema and drops it afterwards.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresFoundgineGatewayExportApprovalStoreIntegrationTest {
    private final Codec codec = new Codec();
    private String url;
    private String schema;
    private PGSimpleDataSource dataSource;
    private PostgresFoundgineGatewayExportApprovalStore store;

    @BeforeAll
    void setUp() throws Exception {
        url = System.getenv("FOUNDGINE_TEST_PG_URL");
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:postgresql:"),
                "Set FOUNDGINE_TEST_PG_URL to run the Postgres integration tests.");
        schema = "fg_ex_" + UUID.randomUUID().toString().replace("-", "");
        execute(DriverManager.getConnection(url), "CREATE SCHEMA " + schema);
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(url);
        dataSource.setCurrentSchema(schema);
        execute(dataSource.getConnection(), EventStoreMigrator.load("005_gateway_export_approvals"));
        store = new PostgresFoundgineGatewayExportApprovalStore(dataSource, codec);
    }

    @AfterAll
    void tearDown() throws Exception {
        if (schema != null) execute(DriverManager.getConnection(url), "DROP SCHEMA " + schema + " CASCADE");
    }

    @Test
    void recordAndEvidenceCommitTogetherAndAnotherInstanceReadsThem() throws Exception {
        var record = record(Instant.now().plusSeconds(600));
        store.create(record, evidence("ExportRequested", record));

        var found = new PostgresFoundgineGatewayExportApprovalStore(dataSource, codec)
                .find(record.handleDigest()).orElseThrow();

        assertEquals(record.exportId(), found.exportId());
        assertEquals(record.requestedBy(), found.requestedBy());
        assertEquals(record.tenant(), found.tenant());
        assertEquals(FoundgineGatewayExportState.PENDING, found.state());
        assertEquals(record.plan().planFingerprint(), found.plan().planFingerprint());
        assertEquals(1, countEvidence(record.exportId()));
    }

    @Test
    void aFailedCreateLeavesNeitherRecordNorEvidence() {
        var record = record(Instant.now().plusSeconds(600));
        var evidence = evidence("ExportRequested", record);
        store.appendEvidence(evidence);

        assertThrows(IllegalStateException.class, () -> store.create(record, evidence));
        assertTrue(store.find(record.handleDigest()).isEmpty());
    }

    @Test
    void onlyOneOfManyConcurrentConsumersWins() throws Exception {
        var record = record(Instant.now().plusSeconds(600));
        store.create(record, evidence("ExportRequested", record));
        var approved = record.approved("bob", Instant.now());
        assertTrue(store.tryUpdate(0, approved, evidence("ExportApproved", approved)));
        var consumed = approved.next(FoundgineGatewayExportState.CONSUMED);

        int wins = 0;
        var pool = Executors.newFixedThreadPool(8);
        try {
            var attempts = new ArrayList<Callable<Boolean>>();
            for (int i = 0; i < 8; i++)
                attempts.add(() -> store.tryUpdate(1, consumed, evidence("ExportConsumed", consumed)));
            for (var result : pool.invokeAll(attempts)) if (result.get()) wins++;
        } finally {
            pool.shutdown();
        }

        assertEquals(1, wins);
        assertEquals(3, countEvidence(record.exportId()));
    }

    @Test
    void theDatabaseClockRefusesToApproveAnExpiredRequest() throws Exception {
        var record = record(Instant.now().minusSeconds(60));
        store.create(record, evidence("ExportRequested", record));
        var approved = record.approved("bob", Instant.now());

        assertFalse(store.tryUpdate(0, approved, evidence("ExportApproved", approved)));
        assertEquals(1, countEvidence(record.exportId()));
    }

    @Test
    void theDatabaseRefusesSelfApproval() {
        var record = record(Instant.now().plusSeconds(600));
        store.create(record, evidence("ExportRequested", record));
        var self = record.approved(record.requestedBy(), Instant.now());

        assertThrows(IllegalStateException.class,
                () -> store.tryUpdate(0, self, evidence("ExportApproved", self)));
    }

    @Test
    void evidenceCannotBeChangedOrRemovedAndSurvivesAPurge() throws Exception {
        var record = record(Instant.now().minusSeconds(60));
        store.create(record, evidence("ExportRequested", record));

        for (var sql : List.of("UPDATE foundgine_gateway_export_evidence SET subject='x'",
                "DELETE FROM foundgine_gateway_export_evidence", "TRUNCATE foundgine_gateway_export_evidence"))
            assertThrows(SQLException.class, () -> execute(dataSource.getConnection(), sql));

        assertTrue(store.purgeExpired(Instant.now(), 100) >= 1);
        assertTrue(store.find(record.handleDigest()).isEmpty());
        assertEquals(1, countEvidence(record.exportId()));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Connection c = connection; Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private long countEvidence(String exportId) throws SQLException {
        try (Connection c = dataSource.getConnection(); var p = c.prepareStatement(
                "SELECT count(*) FROM foundgine_gateway_export_evidence WHERE export_id=?")) {
            p.setString(1, exportId);
            try (ResultSet rows = p.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static FoundgineGatewayExportApproval record(Instant expires) {
        var plan = new PlanApproval(new SemanticRequest(EntityId.create("Customer"), List.of(), null, null),
                newId(), "fingerprint", "model", 1, 1, 1, 1, "alice", Instant.now());
        var digest = new byte[32];
        new SecureRandom().nextBytes(digest);
        return new FoundgineGatewayExportApproval(HexFormat.of().withUpperCase().formatHex(digest), newId(), plan,
                "alice", "t1", expires, FoundgineGatewayExportState.PENDING, null, null, 0);
    }

    private static FoundgineGatewayApprovalEvidence evidence(String type, FoundgineGatewayExportApproval record) {
        return new FoundgineGatewayApprovalEvidence(newId(), type, "alice", record.tenant(),
                record.plan().planFingerprint(), Instant.now(), record.expiresAt(), record.exportId(),
                record.requestedBy());
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** Test double: keeps plans in memory. A real host serializes and encrypts them. */
    private static final class Codec implements FoundgineGatewayExportPlanCodec {
        private final Map<String, PlanApproval> plans = new ConcurrentHashMap<>();

        @Override public String encodePlan(PlanApproval plan) {
            var key = newId();
            plans.put(key, plan);
            return key;
        }

        @Override public PlanApproval decodePlan(String payload) {
            return plans.get(payload);
        }
    }
}
