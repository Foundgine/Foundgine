package com.foundgine.providers.recovery.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionState;
import com.foundgine.runtime.recovery.MutationReconciliationReport;
import com.foundgine.runtime.recovery.MutationRecovery;
import com.foundgine.runtime.recovery.MutationRecoveryLeaseOptions;
import com.foundgine.runtime.recovery.MutationRecoveryWorker;
import com.foundgine.runtime.recovery.MutationRecoveryWorkerOptions;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Recovery ownership against a real PostgreSQL: the heartbeat keeps the database lease, a lost or expired lease stops the
 * worker and is enforced by the SQL fence, and two replicas never reconcile one record at the same time.
 * Needs {@code FOUNDGINE_POSTGRES_JDBC_URL}; skipped otherwise.
 */
class PostgresMutationRecoveryOwnershipTest {
    // Lease 1.5 s, renewed every 300 ms, ownership assumed lost 300 ms before the worst-case expiry.
    private static final MutationRecoveryLeaseOptions FAST = new MutationRecoveryLeaseOptions(
            Duration.ofMillis(1500), Duration.ofMillis(300), Duration.ofMillis(300), Duration.ofMillis(100));

    private static DataSource dataSource() {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(),
                "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL recovery ownership tests.");
        var ds = new PGSimpleDataSource();
        ds.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(ds);
        return ds;
    }

    private static MutationExecutionRecord abandoned(String key) {
        Instant now = Instant.now();
        String requestId = "req-" + UUID.randomUUID().toString().replace("-", "");
        var receipt = new ExecutionReceipt(requestId, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
                now.minusSeconds(120), now.minusSeconds(120), List.of(1), List.of("write"), "pending", null, null, null,
                null, null, null);
        return new MutationExecutionRecord("t", "s", key, requestId, "plan", "corr-" + key, MutationExecutionState.STARTED,
                1, 0, now.minusSeconds(120), now.minusSeconds(120), now.minusSeconds(60), receipt, List.of(), false, null);
    }

    private static String newKey() {
        return "own-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static MutationRecovery recovery(DataSource ds, com.foundgine.core.execution.mutation.IMutationReconciler r) {
        return new MutationRecovery(new PostgresMutationExecutionLedger(ds), r, new InMemoryAuditLog(), Clock.systemUTC(), FAST);
    }

    private static void sql(DataSource ds, String statement, Object... args) throws Exception {
        try (Connection c = ds.getConnection(); var p = c.prepareStatement(statement)) {
            for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
            p.executeUpdate();
        }
    }

    private static long leaseEpoch(DataSource ds, String requestId) throws Exception {
        try (Connection c = ds.getConnection();
                var p = c.prepareStatement("SELECT lease_epoch FROM foundgine_mutation_recovery_lease WHERE request_id=?")) {
            p.setString(1, requestId);
            try (var r = p.executeQuery()) { return r.next() ? r.getLong(1) : -1; }
        }
    }

    @Test
    void theHeartbeatKeepsTheDatabaseLeaseThroughAReconciliationLongerThanTheLease() throws Exception {
        var ds = dataSource();
        var ledger = new PostgresMutationExecutionLedger(ds);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);

        // A second replica keeps trying to take the lease while the provider call (2.7x the lease) is running.
        var stop = new AtomicBoolean();
        var stolen = new AtomicBoolean();
        var rival = new PostgresMutationExecutionLedger(ds);
        var rivalThread = new Thread(() -> {
            while (!stop.get()) {
                if (rival.tryAcquireRecoveryLease(rec.requestId(), "rival", Duration.ofSeconds(30)).isPresent()) stolen.set(true);
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        });
        MutationReconciliationReport report;
        try {
            report = recovery(ds, q -> {
                rivalThread.start(); // the worker owns the lease by now; the rival starts competing
                try {
                    Thread.sleep(4_000);
                    stop.set(true); // the rival stops while the worker still holds the lease; releasing it later is legitimate
                    rivalThread.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return MutationReconciliationVerdict.notApplied("tombstoned");
            }).reconcile("t", "s", rec.idempotencyKey());
        } finally {
            stop.set(true);
            if (rivalThread.isAlive() || rivalThread.getState() != Thread.State.NEW) rivalThread.join();
        }
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome(), report.detail());
        assertFalse(stolen.get(), "the rival must not acquire while the heartbeat holds the lease");
        assertEquals(MutationExecutionState.ABORTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());
        assertEquals(1L, leaseEpoch(ds, rec.requestId()), "the same epoch was held for the whole reconciliation");
    }

    @Test
    void aLeaseTakenOverInTheDatabaseStopsTheProviderCallAndNothingSettles() throws Exception {
        var ds = dataSource();
        var ledger = new PostgresMutationExecutionLedger(ds);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var interrupted = new CountDownLatch(1);
        var report = recovery(ds, q -> {
            try {
                // Another replica takes over: new owner and a higher epoch, still unexpired.
                sql(ds, "UPDATE foundgine_mutation_recovery_lease SET owner_id='intruder', lease_epoch=lease_epoch+1, "
                        + "expires_at=clock_timestamp() + interval '1 minute' WHERE request_id=?", rec.requestId());
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", rec.idempotencyKey());

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertEquals(MutationRecovery.OWNERSHIP_LOST_DETAIL, report.detail());
        assertTrue(interrupted.await(3, TimeUnit.SECONDS), "the provider call must be interrupted");
        var stored = ledger.findByRequestId(rec.requestId()).orElseThrow();
        assertNotEquals(MutationExecutionState.COMMITTED, stored.state());
        assertNotEquals(MutationExecutionState.ABORTED, stored.state());
        assertEquals(2L, leaseEpoch(ds, rec.requestId()));
    }

    @Test
    void anExpiredLeaseIsRefusedBySqlEvenWhenTheProviderIgnoresTheInterrupt() throws Exception {
        var ds = dataSource();
        var ledger = new PostgresMutationExecutionLedger(ds);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var report = recovery(ds, q -> {
            try {
                sql(ds, "UPDATE foundgine_mutation_recovery_lease SET expires_at=clock_timestamp() - interval '1 second' "
                        + "WHERE request_id=?", rec.requestId());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            long end = System.nanoTime() + Duration.ofMillis(1500).toNanos();
            while (System.nanoTime() < end) Thread.onSpinWait(); // ignores the interrupt and still answers "applied"
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", rec.idempotencyKey());

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertNotEquals(MutationExecutionState.COMMITTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());
    }

    @Test
    void twoReplicasNeverReconcileTheSameRecordAtTheSameTime() throws Exception {
        var ds = dataSource();
        var seedLedger = new PostgresMutationExecutionLedger(ds);
        var keys = new ArrayList<String>();
        for (int i = 0; i < 16; i++) {
            var rec = abandoned(newKey());
            seedLedger.tryCreate(rec);
            keys.add(rec.idempotencyKey());
        }
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
        var overlap = new AtomicBoolean();
        com.foundgine.core.execution.mutation.IMutationReconciler provider = q -> {
            if (!keys.contains(q.idempotencyKey())) return MutationReconciliationVerdict.unknown("not ours");
            calls.computeIfAbsent(q.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet();
            if (running.computeIfAbsent(q.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet() > 1) overlap.set(true);
            try { Thread.sleep(60); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            running.get(q.idempotencyKey()).decrementAndGet();
            return MutationReconciliationVerdict.notApplied("gone");
        };
        var options = MutationRecoveryWorkerOptions.defaults().withBatchSize(100).withMaxConcurrency(4).withJitterFraction(0);
        var workers = List.of(new MutationRecoveryWorker(recovery(ds, provider), options),
                new MutationRecoveryWorker(recovery(ds, provider), options));
        var start = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        for (var w : workers) {
            var t = new Thread(() -> {
                try { start.await(); w.runOnce(); } catch (Exception e) { throw new IllegalStateException(e); }
            });
            t.start();
            threads.add(t);
        }
        start.countDown();
        for (var t : threads) t.join();
        // A second pass settles anything one replica had to skip because the other held the lease.
        for (var w : workers) w.runOnce();

        assertFalse(overlap.get(), "a record was reconciled by both replicas at once");
        for (var key : keys) {
            assertEquals(MutationExecutionState.ABORTED, seedLedger.find("t", "s", key).orElseThrow().state(), key);
            assertEquals(1, calls.get(key).get(), "provider consulted exactly once for " + key);
        }
    }
}
