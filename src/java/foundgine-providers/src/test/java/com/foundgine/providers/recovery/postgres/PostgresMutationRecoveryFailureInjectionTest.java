package com.foundgine.providers.recovery.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.mutation.IMutationReconciler;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.runtime.recovery.IMutationExecutionLedger;
import com.foundgine.runtime.recovery.IMutationRecoveryLeaseStore;
import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionState;
import com.foundgine.runtime.recovery.MutationReconciliationReport;
import com.foundgine.runtime.recovery.MutationRecovery;
import com.foundgine.runtime.recovery.MutationRecoveryLeaseOptions;
import com.foundgine.runtime.recovery.MutationRecoveryWorker;
import com.foundgine.runtime.recovery.MutationRecoveryWorkerOptions;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Random;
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
 * Failure injection for distributed recovery against a real PostgreSQL: database outage, a replica that dies holding a
 * lease, a flaky provider across several replicas, and worker shutdown. Needs {@code FOUNDGINE_POSTGRES_JDBC_URL}.
 */
class PostgresMutationRecoveryFailureInjectionTest {
    private static final MutationRecoveryLeaseOptions FAST = new MutationRecoveryLeaseOptions(
            Duration.ofMillis(1500), Duration.ofMillis(300), Duration.ofMillis(300), Duration.ofMillis(100));

    /** A data source whose connections can be cut, to simulate an unreachable database. */
    private static final class Switchable {
        final PGSimpleDataSource real = new PGSimpleDataSource();
        final AtomicBoolean down = new AtomicBoolean();
        final DataSource ds = (DataSource) Proxy.newProxyInstance(Switchable.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if (down.get() && method.getName().equals("getConnection"))
                        throw new SQLException("simulated database outage");
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * Delegates to the real ledger and counts the fenced updates that actually settled a record. A provider answer that
     * recovery discards because ownership could not be proven is not a settlement, so it must not be counted.
     */
    private static final class CountingLedger implements IMutationExecutionLedger, IMutationRecoveryLeaseStore {
        final PostgresMutationExecutionLedger d;
        final Map<String, AtomicInteger> settled;
        CountingLedger(PostgresMutationExecutionLedger d, Map<String, AtomicInteger> settled) { this.d = d; this.settled = settled; }
        @Override public Optional<RecoveryLease> tryAcquireRecoveryLease(String r, String o, Duration x) { return d.tryAcquireRecoveryLease(r, o, x); }
        @Override public Optional<RecoveryLease> tryRenewRecoveryLease(RecoveryLease l, Duration x) { return d.tryRenewRecoveryLease(l, x); }
        @Override public void releaseRecoveryLease(RecoveryLease l) { d.releaseRecoveryLease(l); }
        @Override public Optional<MutationExecutionRecord> tryUpdateWithRecoveryLease(long v, MutationExecutionRecord u, RecoveryLease l) {
            var r = d.tryUpdateWithRecoveryLease(v, u, l);
            if (r.isPresent() && u.state() == MutationExecutionState.ABORTED)
                settled.computeIfAbsent(u.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet();
            return r;
        }
        @Override public CreateResult tryCreate(MutationExecutionRecord r) { return d.tryCreate(r); }
        @Override public Optional<MutationExecutionRecord> tryUpdate(long v, MutationExecutionRecord u) { return d.tryUpdate(v, u); }
        @Override public Optional<MutationExecutionRecord> find(String a, String b, String c) { return d.find(a, b, c); }
        @Override public Optional<MutationExecutionRecord> find(String a, String b, String c, String e, String f) { return d.find(a, b, c, e, f); }
        @Override public Optional<MutationExecutionRecord> findByRequestId(String r) { return d.findByRequestId(r); }
        @Override public List<MutationExecutionRecord> listUnresolved(int n) { return d.listUnresolved(n); }
    }

    private static Switchable database() {
        String url = System.getenv("FOUNDGINE_POSTGRES_JDBC_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(),
                "Set FOUNDGINE_POSTGRES_JDBC_URL to run PostgreSQL recovery failure-injection tests.");
        var s = new Switchable();
        s.real.setURL(url);
        PostgresMutationExecutionLedgerMigrator.apply(s.real);
        return s;
    }

    /**
     * The background worker scans every unresolved record in the table, oldest first, so tests that run it need the
     * ledger to hold only their own records. They clear the ledger first: point FOUNDGINE_POSTGRES_JDBC_URL at a
     * dedicated test database, never at one that holds real executions.
     */
    private static void clearLedger(Switchable db) throws Exception {
        try (Connection c = db.real.getConnection(); var st = c.createStatement()) {
            // Refuse loudly (rather than skip) when this does not look like a throwaway database.
            String name;
            try (var r = st.executeQuery("SELECT current_database()")) { r.next(); name = r.getString(1); }
            if (!name.toLowerCase(java.util.Locale.ROOT).matches(".*(test|e2e|ci|scratch).*"))
                throw new IllegalStateException("Refusing to delete the mutation ledger of database '" + name
                        + "': its name does not look like a test database (expected test, e2e, ci or scratch in the name).");
            st.executeUpdate("DELETE FROM foundgine_mutation_execution_ledger"); // leases cascade
        }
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
        return "fi-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static MutationRecovery recovery(DataSource ds, IMutationReconciler r) {
        return new MutationRecovery(new PostgresMutationExecutionLedger(ds), r, new InMemoryAuditLog(), Clock.systemUTC(), FAST);
    }

    private static long leaseEpoch(DataSource ds, String requestId) throws Exception {
        try (Connection c = ds.getConnection();
                var p = c.prepareStatement("SELECT lease_epoch FROM foundgine_mutation_recovery_lease WHERE request_id=?")) {
            p.setString(1, requestId);
            try (var r = p.executeQuery()) { return r.next() ? r.getLong(1) : -1; }
        }
    }

    private static boolean leaseExpired(DataSource ds, String requestId) throws Exception {
        try (Connection c = ds.getConnection();
                var p = c.prepareStatement("SELECT expires_at <= clock_timestamp() FROM foundgine_mutation_recovery_lease WHERE request_id=?")) {
            p.setString(1, requestId);
            try (var r = p.executeQuery()) { return r.next() && r.getBoolean(1); }
        }
    }

    @Test
    void aDatabaseOutageDuringTheProviderCallEndsOwnershipAndALaterOwnerSettles() throws Exception {
        var db = database();
        var ledger = new PostgresMutationExecutionLedger(db.real);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var interrupted = new CountDownLatch(1);

        var first = recovery(db.ds, q -> {
            db.down.set(true); // the heartbeat can no longer renew
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return MutationReconciliationVerdict.applied("late evidence");
        }).reconcile("t", "s", rec.idempotencyKey());
        db.down.set(false);

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, first.outcome());
        assertEquals(MutationRecovery.OWNERSHIP_LOST_DETAIL, first.detail());
        assertTrue(interrupted.await(3, TimeUnit.SECONDS), "the provider call must be stopped when ownership cannot be proven");
        assertNotEquals(MutationExecutionState.COMMITTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());

        // The database is back. Once the old lease has run out, another worker takes over with a higher epoch.
        var calls = new AtomicInteger();
        var second = recovery(db.real, q -> {
            calls.incrementAndGet();
            return MutationReconciliationVerdict.notApplied("tombstoned");
        });
        MutationReconciliationReport report = null;
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            report = second.reconcile("t", "s", rec.idempotencyKey());
            if (report.outcome() != MutationReconciliationReport.Outcome.IN_PROGRESS) break;
            Thread.sleep(200);
        }
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome(), report.detail());
        assertEquals(1, calls.get());
        assertTrue(leaseEpoch(db.real, rec.requestId()) >= 2, "the takeover used a higher fencing epoch");
    }

    @Test
    void aReplicaThatDiesHoldingTheLeaseBlocksOthersOnlyUntilItExpires() throws Exception {
        var db = database();
        var ledger = new PostgresMutationExecutionLedger(db.real);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        // A replica acquired the lease and then died: it never renews and never releases.
        assertTrue(ledger.tryAcquireRecoveryLease(rec.requestId(), "dead-replica", Duration.ofMillis(1200)).isPresent());

        var calls = new AtomicInteger();
        var survivor = recovery(db.real, q -> {
            calls.incrementAndGet();
            return MutationReconciliationVerdict.notApplied("tombstoned");
        });
        var blocked = survivor.reconcile("t", "s", rec.idempotencyKey());
        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, blocked.outcome());
        assertEquals(0, calls.get(), "the provider must not be consulted while another owner holds the lease");

        Thread.sleep(1400);
        var report = survivor.reconcile("t", "s", rec.idempotencyKey());
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome(), report.detail());
        assertEquals(1, calls.get());
        assertEquals(2L, leaseEpoch(db.real, rec.requestId()));
    }

    @Test
    void severalReplicasWithAFlakyProviderEventuallySettleEverythingExactlyOnce() throws Exception {
        var db = database();
        clearLedger(db);
        var seed = new PostgresMutationExecutionLedger(db.real);
        var keys = new ArrayList<String>();
        for (int i = 0; i < 40; i++) {
            var rec = abandoned(newKey());
            seed.tryCreate(rec);
            keys.add(rec.idempotencyKey());
        }
        var random = new Random(42);
        Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> settled = new ConcurrentHashMap<>(); // fenced updates that settled the record
        var overlap = new AtomicBoolean();
        IMutationReconciler flaky = q -> {
            if (!keys.contains(q.idempotencyKey())) return MutationReconciliationVerdict.unknown("not ours");
            if (running.computeIfAbsent(q.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet() > 1) overlap.set(true);
            try {
                int roll;
                synchronized (random) { roll = random.nextInt(100); }
                try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                if (roll < 25) throw new IllegalStateException("provider timeout");
                if (roll < 45) return MutationReconciliationVerdict.unknown("not yet visible");
                return MutationReconciliationVerdict.notApplied("tombstoned");
            } finally {
                running.get(q.idempotencyKey()).decrementAndGet();
            }
        };
        var options = MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofMillis(40))
                .withMaxRecordBackoff(Duration.ofMillis(160)).withBatchSize(20).withMaxConcurrency(3).withJitterFraction(0);
        var workers = new ArrayList<MutationRecoveryWorker>();
        for (int i = 0; i < 4; i++)
            workers.add(new MutationRecoveryWorker(new MutationRecovery(
                    new CountingLedger(new PostgresMutationExecutionLedger(db.ds), settled), flaky, new InMemoryAuditLog(),
                    Clock.systemUTC(), FAST), options));

        var done = new AtomicBoolean();
        var threads = new ArrayList<Thread>();
        for (var w : workers) {
            var t = new Thread(() -> {
                try {
                    while (!done.get()) {
                        try { w.runOnce(); } catch (RuntimeException ignored) { /* a pass may fail; the next retries */ }
                        Thread.sleep(40);
                    }
                } catch (InterruptedException e) {
                    // stopping
                }
            });
            t.start();
            threads.add(t);
        }
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        boolean all = false;
        while (System.nanoTime() < deadline && !all) {
            all = true;
            for (var key : keys)
                if (seed.find("t", "s", key).orElseThrow().state() != MutationExecutionState.ABORTED) { all = false; break; }
            if (!all) Thread.sleep(100);
        }
        done.set(true);
        for (var t : threads) t.join();

        assertFalse(overlap.get(), "a record was reconciled by two replicas at once");
        assertTrue(all, "every record settles despite provider timeouts and unknown answers");
        // A provider answer may be discarded when ownership cannot be proven; that is not a settlement. What must hold
        // is that the fenced ledger accepted exactly one settling update per record.
        for (var key : keys)
            assertEquals(1, settled.get(key).get(), "exactly one fenced update settled " + key);
    }

    @Test
    void closingAWorkerMidReconciliationStopsTheProviderCallAndFreesTheLease() throws Exception {
        var db = database();
        clearLedger(db);
        var ledger = new PostgresMutationExecutionLedger(db.real);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var inCall = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var options = MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofMillis(20)).withJitterFraction(0);
        var worker = new MutationRecoveryWorker(recovery(db.ds, q -> {
            if (!q.idempotencyKey().equals(rec.idempotencyKey())) return MutationReconciliationVerdict.unknown("not ours");
            inCall.countDown();
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return MutationReconciliationVerdict.applied("late evidence");
        }), options);

        worker.start();
        assertTrue(inCall.await(10, TimeUnit.SECONDS), "the worker should pick the record up");
        worker.close();

        assertTrue(interrupted.await(3, TimeUnit.SECONDS), "shutdown must stop the provider call");
        assertFalse(worker.status().running());
        assertNotEquals(MutationExecutionState.COMMITTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!leaseExpired(db.real, rec.requestId()) && System.nanoTime() < deadline) Thread.sleep(50);
        assertTrue(leaseExpired(db.real, rec.requestId()), "the lease is released on shutdown, not left to time out");
        assertTrue(new PostgresMutationExecutionLedger(db.real)
                .tryAcquireRecoveryLease(rec.requestId(), "next-replica", Duration.ofSeconds(5)).isPresent());
    }

    @Test
    void theBackgroundLoopSurvivesADatabaseOutageAndResumes() throws Exception {
        var db = database();
        clearLedger(db);
        var seed = new PostgresMutationExecutionLedger(db.real);
        var rec = abandoned(newKey());
        seed.tryCreate(rec);
        var options = MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofMillis(30)).withJitterFraction(0);
        db.down.set(true);
        try (var worker = new MutationRecoveryWorker(recovery(db.ds, q -> q.idempotencyKey().equals(rec.idempotencyKey())
                ? MutationReconciliationVerdict.notApplied("tombstoned") : MutationReconciliationVerdict.unknown("not ours")), options)) {
            worker.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (worker.status().failedPasses() < 2 && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue(worker.status().failedPasses() >= 2, "passes fail while the database is down");
            assertTrue(worker.status().running(), "the loop keeps running through the outage");
            assertEquals(MutationExecutionState.STARTED, seed.find("t", "s", rec.idempotencyKey()).orElseThrow().state());

            db.down.set(false);
            deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (seed.find("t", "s", rec.idempotencyKey()).orElseThrow().state() != MutationExecutionState.ABORTED
                    && System.nanoTime() < deadline) Thread.sleep(50);
            assertEquals(MutationExecutionState.ABORTED, seed.find("t", "s", rec.idempotencyKey()).orElseThrow().state());
        }
    }
}
