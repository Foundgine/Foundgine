package com.foundgine.providers.recovery.postgres;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionRecordJson;
import com.foundgine.runtime.recovery.MutationExecutionState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class PostgresMutationExecutionLedgerTest {
    private static MutationExecutionRecord fixture() throws Exception {
        String configured = System.getProperty("foundgine.conformance.dir");
        Path path = Path.of(configured == null ? "../../conformance" : configured).resolve("mutation-ledger-journal.jsonl");
        var r = MutationExecutionRecordJson.fromJson(Files.readAllLines(path).get(0));
        return new MutationExecutionRecord(r.tenant(), r.subject(), "pg-ledger-" + java.util.UUID.randomUUID().toString().replace("-", ""),
                "req-" + java.util.UUID.randomUUID().toString().replace("-", ""), r.planFingerprint(), r.correlationId(), r.state(), r.attempt(), 0,
                r.startedAt(), r.updatedAt(), r.leaseExpiresAt(), r.receipt(), r.affectedRows(), r.auditAcknowledged(), r.resolution());
    }

    @Test void sameIdempotencyKeyIsIndependentAcrossSemanticVersionsAndContractFingerprints() throws Exception {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL mutation ledger integration tests.");
        var ds = new PGSimpleDataSource(); ds.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(ds);
        var ledger = new PostgresMutationExecutionLedger(ds);
        var seed = fixture();
        String key = "pg-version-scope-" + java.util.UUID.randomUUID().toString().replace("-", "");
        java.util.function.BiFunction<String, String, MutationExecutionRecord> scoped = (version, fingerprint) ->
                new MutationExecutionRecord(seed.tenant(), seed.subject(), key,
                        "req-" + java.util.UUID.randomUUID().toString().replace("-", ""), seed.planFingerprint(),
                        seed.correlationId(), seed.state(), seed.attempt(), 0, seed.startedAt(), seed.updatedAt(),
                        seed.leaseExpiresAt(), seed.receipt(), seed.affectedRows(), seed.auditAcknowledged(),
                        seed.resolution(), version, fingerprint);
        var v1a = scoped.apply("v1", "contract-a");
        var v1b = scoped.apply("v1", "contract-b");
        var v2 = scoped.apply("v2", "contract-b");
        assertTrue(ledger.tryCreate(v1a).created());
        assertTrue(ledger.tryCreate(v1b).created());
        assertTrue(ledger.tryCreate(v2).created());
        assertEquals(v1a.requestId(), ledger.find(seed.tenant(), seed.subject(), key, "v1", "contract-a").orElseThrow().requestId());
        assertEquals(v1b.requestId(), ledger.find(seed.tenant(), seed.subject(), key, "v1", "contract-b").orElseThrow().requestId());
        assertEquals(v2.requestId(), ledger.find(seed.tenant(), seed.subject(), key, "v2", "contract-b").orElseThrow().requestId());
        assertTrue(ledger.find(seed.tenant(), seed.subject(), key).isEmpty());
    }

    @Test void recoveryLeaseIsExclusiveAndFencesASupersededWorker() throws Exception {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL mutation ledger integration tests.");
        var ds = new PGSimpleDataSource(); ds.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(ds);
        var a = new PostgresMutationExecutionLedger(ds);
        var b = new PostgresMutationExecutionLedger(ds);
        var seed = fixture();
        var created = a.tryCreate(seed);
        var first = a.tryAcquireRecoveryLease(seed.requestId(), "replica-a", java.time.Duration.ofMinutes(1)).orElseThrow();
        assertTrue(b.tryAcquireRecoveryLease(seed.requestId(), "replica-b", java.time.Duration.ofMinutes(1)).isEmpty());
        a.releaseRecoveryLease(first);
        var second = b.tryAcquireRecoveryLease(seed.requestId(), "replica-b", java.time.Duration.ofMinutes(1)).orElseThrow();
        assertTrue(second.epoch() > first.epoch());
        var next = created.record().transition(MutationExecutionState.IN_DOUBT, Instant.now(),
                created.record().receipt(), created.record().affectedRows(), "recovered by replica b");
        assertTrue(a.tryUpdateWithRecoveryLease(created.record().version(), next, first).isEmpty());
        assertTrue(b.tryUpdateWithRecoveryLease(created.record().version(), next, second).isPresent());
        b.releaseRecoveryLease(second);
    }

    @Test void expiredRecoveryLeaseCanBeTakenOverWithAHigherEpoch() throws Exception {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL mutation ledger integration tests.");
        var ds = new PGSimpleDataSource(); ds.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(ds);
        var ledger = new PostgresMutationExecutionLedger(ds);
        var seed = fixture();
        assertTrue(ledger.tryCreate(seed).created());
        var first = ledger.tryAcquireRecoveryLease(seed.requestId(), "replica-a", java.time.Duration.ofMillis(150)).orElseThrow();
        Thread.sleep(350);
        var takeover = ledger.tryAcquireRecoveryLease(seed.requestId(), "replica-b", java.time.Duration.ofMinutes(1)).orElseThrow();
        assertTrue(takeover.epoch() > first.epoch());
        ledger.releaseRecoveryLease(takeover);
    }

    @Test void coordinatesCreateCasAndUnresolvedRecoveryAcrossInstances() throws Exception {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL mutation ledger integration tests.");
        var ds = new PGSimpleDataSource(); ds.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(ds);
        var a = new PostgresMutationExecutionLedger(ds);
        var b = new PostgresMutationExecutionLedger(ds);
        var seed = fixture();
        var first = a.tryCreate(seed);
        assertTrue(first.created());
        assertEquals(1, first.record().version());
        var duplicate = b.tryCreate(seed);
        assertFalse(duplicate.created());
        assertEquals(first.record().requestId(), duplicate.record().requestId());
        assertTrue(b.listUnresolved(100).stream().anyMatch(r -> r.requestId().equals(seed.requestId())));
        var moved = first.record().transition(MutationExecutionState.IN_DOUBT, Instant.now(),
                first.record().receipt(), first.record().affectedRows(), "test: provider outcome unknown");
        assertTrue(b.tryUpdate(1, moved).isPresent());
        assertEquals(2, a.find(seed.tenant(), seed.subject(), seed.idempotencyKey()).orElseThrow().version());
        assertTrue(a.findByRequestId(seed.requestId()).isPresent());
        assertTrue(a.listUnresolved(100).stream().anyMatch(r -> r.state() == MutationExecutionState.IN_DOUBT));
    }
}
