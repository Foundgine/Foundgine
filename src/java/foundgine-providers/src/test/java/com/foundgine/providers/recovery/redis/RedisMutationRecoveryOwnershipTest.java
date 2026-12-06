package com.foundgine.providers.recovery.redis;

import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.abandoned;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.newKey;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.prefix;
import static com.foundgine.providers.recovery.redis.RedisLedgerFixtures.serverMillis;
import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.mutation.IMutationReconciler;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.providers.tools.mcp.redis.RedisScriptBackend;
import com.foundgine.providers.tools.mcp.redis.RespRedis;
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
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Recovery ownership and failure injection against a real Redis-protocol server, with the same scenarios as the PostgreSQL
 * tests: the heartbeat keeps the lease, a lost or expired lease stops the worker and is refused by the Lua fence, replicas
 * never reconcile one record at once, and an outage or a dead replica never lets two owners settle. Each test uses its own
 * key prefix. Skipped unless {@code FOUNDGINE_REDIS=host:port} is set.
 */
class RedisMutationRecoveryOwnershipTest {
    private static final MutationRecoveryLeaseOptions FAST = new MutationRecoveryLeaseOptions(
            Duration.ofMillis(1500), Duration.ofMillis(300), Duration.ofMillis(300), Duration.ofMillis(100));

    /** A backend whose connection can be cut, to simulate an unreachable Redis. */
    private static final class Switchable implements RedisScriptBackend {
        final RespRedis real = RedisLedgerFixtures.server();
        final AtomicBoolean down = new AtomicBoolean();
        @Override public List<String> eval(String script, List<String> keys, List<String> args) {
            if (down.get()) throw new RuntimeException("simulated Redis outage");
            return real.eval(script, keys, args);
        }
    }

    /** Counts the fenced updates that actually settled a record (a discarded provider answer is not a settlement). */
    private static final class CountingLedger implements IMutationExecutionLedger, IMutationRecoveryLeaseStore {
        final RedisMutationExecutionLedger d;
        final Map<String, AtomicInteger> settled;
        CountingLedger(RedisMutationExecutionLedger d, Map<String, AtomicInteger> settled) { this.d = d; this.settled = settled; }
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

    private static MutationRecovery recovery(RedisScriptBackend backend, String prefix, IMutationReconciler r) {
        return new MutationRecovery(new RedisMutationExecutionLedger(backend, prefix), r, new InMemoryAuditLog(),
                Clock.systemUTC(), FAST);
    }

    private static String leaseKey(String prefix, String requestId) { return prefix + "lease:" + requestId; }

    private static long leaseEpoch(RespRedis r, String prefix, String requestId) {
        Object v = r.command("HGET", leaseKey(prefix, requestId), "epoch");
        return v == null ? -1 : Long.parseLong((String) v);
    }

    private static boolean leaseExpired(RespRedis r, String prefix, String requestId) {
        Object v = r.command("HGET", leaseKey(prefix, requestId), "expires");
        return v != null && Long.parseLong((String) v) <= serverMillis(r);
    }

    @Test
    void theHeartbeatKeepsTheRedisLeaseThroughAReconciliationLongerThanTheLease() throws Exception {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var ledger = new RedisMutationExecutionLedger(r, p);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);

        var stop = new AtomicBoolean();
        var stolen = new AtomicBoolean();
        var rival = new RedisMutationExecutionLedger(r, p);
        var rivalThread = new Thread(() -> {
            while (!stop.get()) {
                if (rival.tryAcquireRecoveryLease(rec.requestId(), "rival", Duration.ofSeconds(30)).isPresent()) stolen.set(true);
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
        });
        MutationReconciliationReport report;
        try {
            report = recovery(r, p, q -> {
                rivalThread.start(); // the worker owns the lease by now; the rival starts competing
                try {
                    Thread.sleep(4_000);
                    stop.set(true);
                    rivalThread.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return MutationReconciliationVerdict.notApplied("tombstoned");
            }).reconcile("t", "s", rec.idempotencyKey());
        } finally {
            stop.set(true);
            if (rivalThread.getState() != Thread.State.NEW) rivalThread.join();
        }
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome(), report.detail());
        assertFalse(stolen.get(), "the rival must not acquire while the heartbeat holds the lease");
        assertEquals(MutationExecutionState.ABORTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());
        assertEquals(1L, leaseEpoch(r, p, rec.requestId()), "the same epoch was held for the whole reconciliation");
    }

    @Test
    void aLeaseTakenOverOnTheServerStopsTheProviderCallAndNothingSettles() throws Exception {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var ledger = new RedisMutationExecutionLedger(r, p);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var interrupted = new CountDownLatch(1);
        var report = recovery(r, p, q -> {
            try {
                String k = leaseKey(p, rec.requestId()); // another replica takes over: new owner, higher epoch, unexpired
                r.command("HSET", k, "owner", "intruder");
                r.command("HINCRBY", k, "epoch", 1);
                r.command("HSET", k, "expires", Long.toString(serverMillis(r) + 60_000));
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", rec.idempotencyKey());

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertEquals(MutationRecovery.OWNERSHIP_LOST_DETAIL, report.detail());
        assertTrue(interrupted.await(3, TimeUnit.SECONDS), "the provider call must be interrupted");
        var stored = ledger.findByRequestId(rec.requestId()).orElseThrow();
        assertNotEquals(MutationExecutionState.COMMITTED, stored.state());
        assertNotEquals(MutationExecutionState.ABORTED, stored.state());
        assertEquals(2L, leaseEpoch(r, p, rec.requestId()));
    }

    @Test
    void anExpiredLeaseIsRefusedByTheFenceEvenWhenTheProviderIgnoresTheInterrupt() {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var ledger = new RedisMutationExecutionLedger(r, p);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var report = recovery(r, p, q -> {
            r.command("HSET", leaseKey(p, rec.requestId()), "expires", Long.toString(serverMillis(r) - 1000));
            long end = System.nanoTime() + Duration.ofMillis(1500).toNanos();
            while (System.nanoTime() < end) Thread.onSpinWait(); // ignores the interrupt and still answers "applied"
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", rec.idempotencyKey());

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertNotEquals(MutationExecutionState.COMMITTED, ledger.findByRequestId(rec.requestId()).orElseThrow().state());
    }

    @Test
    void twoReplicasNeverReconcileTheSameRecordAtTheSameTime() throws Exception {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var seed = new RedisMutationExecutionLedger(r, p);
        var keys = new ArrayList<String>();
        for (int i = 0; i < 16; i++) {
            var rec = abandoned(newKey());
            seed.tryCreate(rec);
            keys.add(rec.idempotencyKey());
        }
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
        var overlap = new AtomicBoolean();
        IMutationReconciler provider = q -> {
            calls.computeIfAbsent(q.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet();
            if (running.computeIfAbsent(q.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet() > 1) overlap.set(true);
            try { Thread.sleep(60); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            running.get(q.idempotencyKey()).decrementAndGet();
            return MutationReconciliationVerdict.notApplied("gone");
        };
        var options = MutationRecoveryWorkerOptions.defaults().withBatchSize(100).withMaxConcurrency(4).withJitterFraction(0);
        var workers = List.of(new MutationRecoveryWorker(recovery(r, p, provider), options),
                new MutationRecoveryWorker(recovery(r, p, provider), options));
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
        for (var w : workers) w.runOnce(); // settles anything one replica skipped while the other held the lease

        assertFalse(overlap.get(), "a record was reconciled by both replicas at once");
        for (var key : keys) {
            assertEquals(MutationExecutionState.ABORTED, seed.find("t", "s", key).orElseThrow().state(), key);
            assertEquals(1, calls.get(key).get(), "provider consulted exactly once for " + key);
        }
        assertTrue(seed.listUnresolved(100).isEmpty());
    }

    @Test
    void aRedisOutageDuringTheProviderCallEndsOwnershipAndALaterOwnerSettles() throws Exception {
        var db = new Switchable();
        String p = prefix();
        var ledger = new RedisMutationExecutionLedger(db.real, p);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        var interrupted = new CountDownLatch(1);

        var first = recovery(db, p, q -> {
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

        var calls = new AtomicInteger();
        var second = recovery(db.real, p, q -> {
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
        assertTrue(leaseEpoch(db.real, p, rec.requestId()) >= 2, "the takeover used a higher fencing epoch");
    }

    @Test
    void aReplicaThatDiesHoldingTheLeaseBlocksOthersOnlyUntilItExpires() throws Exception {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var ledger = new RedisMutationExecutionLedger(r, p);
        var rec = abandoned(newKey());
        ledger.tryCreate(rec);
        assertTrue(ledger.tryAcquireRecoveryLease(rec.requestId(), "dead-replica", Duration.ofMillis(1200)).isPresent());

        var calls = new AtomicInteger();
        var survivor = recovery(r, p, q -> {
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
        assertEquals(2L, leaseEpoch(r, p, rec.requestId()));
        assertTrue(leaseExpired(r, p, rec.requestId()), "the survivor released its lease");
    }

    @Test
    void severalReplicasWithAFlakyProviderEventuallySettleEverythingExactlyOnce() throws Exception {
        var r = RedisLedgerFixtures.server();
        String p = prefix();
        var seed = new RedisMutationExecutionLedger(r, p);
        var keys = new ArrayList<String>();
        for (int i = 0; i < 30; i++) {
            var rec = abandoned(newKey());
            seed.tryCreate(rec);
            keys.add(rec.idempotencyKey());
        }
        var random = new Random(42);
        Map<String, AtomicInteger> running = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> settled = new ConcurrentHashMap<>();
        var overlap = new AtomicBoolean();
        IMutationReconciler flaky = q -> {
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
                .withMaxRecordBackoff(Duration.ofMillis(160)).withBatchSize(15).withMaxConcurrency(3).withJitterFraction(0);
        var workers = new ArrayList<MutationRecoveryWorker>();
        for (int i = 0; i < 4; i++)
            workers.add(new MutationRecoveryWorker(new MutationRecovery(
                    new CountingLedger(new RedisMutationExecutionLedger(r, p), settled), flaky, new InMemoryAuditLog(),
                    Clock.systemUTC(), FAST), options));

        var done = new AtomicBoolean();
        var threads = new ArrayList<Thread>();
        for (var w : workers) {
            var t = new Thread(() -> {
                try {
                    while (!done.get()) {
                        try { w.runOnce(); } catch (RuntimeException ignored) { /* the next pass retries */ }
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
        for (var key : keys)
            assertEquals(1, settled.get(key).get(), "exactly one fenced update settled " + key);
        assertTrue(seed.listUnresolved(100).isEmpty());
    }
}
