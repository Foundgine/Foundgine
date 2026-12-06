package com.foundgine.runtime.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.mutation.IMutationReconciler;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Scheduling, deferral, failure isolation and lifecycle of the provider-independent recovery worker. */
class MutationRecoveryWorkerTest {
    private static final Instant T0 = Instant.parse("2026-01-02T03:04:05Z");

    /** A clock tests can move. */
    private static final class MovableClock extends Clock {
        volatile Instant now = T0.plus(Duration.ofHours(1));
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private static MutationExecutionRecord started(String key) {
        var receipt = new ExecutionReceipt("r-" + key, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
                T0, T0, List.of(1), List.of("write"), "pending", null, null, null, null, null, null);
        return new MutationExecutionRecord("t", "s", key, "r-" + key, "plan", "corr-" + key,
                MutationExecutionState.STARTED, 1, 0, T0, T0, T0.plusSeconds(60), receipt, List.of(), false, null);
    }

    private static InMemoryMutationExecutionLedger ledger(String... keys) {
        var l = new InMemoryMutationExecutionLedger();
        for (var k : keys) l.tryCreate(started(k));
        return l;
    }

    private static MutationRecoveryWorkerOptions opts() {
        return MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofSeconds(10))
                .withBatchSize(10).withJitterFraction(0);
    }

    private static MutationRecoveryWorker worker(InMemoryMutationExecutionLedger ledger, IMutationReconciler r,
            MutationRecoveryWorkerOptions o, Clock clock) {
        var recovery = new MutationRecovery(ledger, r, new InMemoryAuditLog(), clock);
        return new MutationRecoveryWorker(recovery, o, clock, () -> 0.5);
    }

    @Test
    void aPassSettlesEveryUnresolvedExecution() throws Exception {
        var ledger = ledger("a", "b", "c");
        var w = worker(ledger, q -> MutationReconciliationVerdict.notApplied("tombstoned"), opts(), new MovableClock());
        var pass = w.runOnce();
        assertEquals(3, pass.listed());
        assertEquals(3, pass.attempted());
        assertEquals(3, pass.aborted());
        assertEquals(0, w.runOnce().attempted(), "settled records are no longer listed");
        assertEquals(3, w.status().aborted());
    }

    @Test
    void anInconclusiveRecordIsDeferredThenRetriedWhenItsBackoffElapses() throws Exception {
        var ledger = ledger("a");
        var calls = new AtomicInteger();
        var clock = new MovableClock();
        var w = worker(ledger, q -> { calls.incrementAndGet(); return MutationReconciliationVerdict.unknown("not yet"); },
                opts(), clock);

        assertEquals(1, w.runOnce().unresolved());
        assertEquals(1, calls.get());
        assertEquals(0, w.runOnce().attempted(), "deferred record is skipped");
        assertEquals(1, calls.get());

        clock.advance(Duration.ofSeconds(11)); // first backoff = pollInterval
        assertEquals(1, w.runOnce().attempted());
        assertEquals(2, calls.get());

        clock.advance(Duration.ofSeconds(11)); // second backoff doubled to 20 s: still deferred
        assertEquals(0, w.runOnce().attempted());
        clock.advance(Duration.ofSeconds(10));
        assertEquals(1, w.runOnce().attempted());
        assertEquals(3, calls.get());
    }

    @Test
    void aDeferredRecordCannotStarveNewerOnes() throws Exception {
        var ledger = ledger("old1", "old2", "new");
        var w = worker(ledger, q -> q.idempotencyKey().startsWith("old")
                        ? MutationReconciliationVerdict.unknown("stuck")
                        : MutationReconciliationVerdict.notApplied("gone"),
                opts().withBatchSize(2), new MovableClock());
        assertEquals(2, w.runOnce().attempted()); // old1, old2 stay in doubt and are deferred
        var second = w.runOnce();
        assertEquals(1, second.attempted(), "the scan widens past the deferred records");
        assertEquals(1, second.aborted());
    }

    @Test
    void aFailingRecordDoesNotStopTheRestOfThePass() throws Exception {
        var ledger = ledger("bad", "good");
        var w = worker(ledger, q -> {
            if (q.idempotencyKey().equals("bad")) throw new IllegalStateException("provider down");
            return MutationReconciliationVerdict.notApplied("gone");
        }, opts(), new MovableClock());
        var pass = w.runOnce();
        assertEquals(2, pass.attempted());
        assertEquals(1, pass.aborted() + pass.committed());
        assertEquals(1, pass.unresolved() + pass.failed());
        assertEquals(MutationExecutionState.ABORTED, ledger.find("t", "s", "good").orElseThrow().state());
    }

    @Test
    void concurrencyIsBounded() throws Exception {
        var keys = new ArrayList<String>();
        for (int i = 0; i < 8; i++) keys.add("k" + i);
        var ledger = ledger(keys.toArray(String[]::new));
        var running = new AtomicInteger();
        var peak = new AtomicInteger();
        var w = worker(ledger, q -> {
            int now = running.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            try { Thread.sleep(40); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            running.decrementAndGet();
            return MutationReconciliationVerdict.notApplied("gone");
        }, opts().withMaxConcurrency(2), new MovableClock());
        assertEquals(8, w.runOnce().aborted());
        assertTrue(peak.get() <= 2, "peak concurrency " + peak.get());
        assertTrue(peak.get() >= 2, "work did run in parallel, peak " + peak.get());
    }

    @Test
    void aListingFailureSurfacesFromThePass() {
        var broken = new InMemoryMutationExecutionLedger() {
            @Override public List<MutationExecutionRecord> listUnresolved(int limit) {
                throw new IllegalStateException("ledger unreachable");
            }
        };
        var w = worker(broken, q -> MutationReconciliationVerdict.unknown("x"), opts(), new MovableClock());
        assertThrows(IllegalStateException.class, w::runOnce);
    }

    @Test
    void backoffDoublesAndIsCapped() {
        var base = Duration.ofSeconds(30);
        var max = Duration.ofMinutes(5);
        assertEquals(Duration.ofSeconds(30), MutationRecoveryWorker.backoff(base, 1, max));
        assertEquals(Duration.ofSeconds(60), MutationRecoveryWorker.backoff(base, 2, max));
        assertEquals(Duration.ofSeconds(120), MutationRecoveryWorker.backoff(base, 3, max));
        assertEquals(max, MutationRecoveryWorker.backoff(base, 5, max));
        assertEquals(max, MutationRecoveryWorker.backoff(base, 1_000, max));
    }

    @Test
    void theBackgroundLoopRunsPassesAndStopsOnClose() throws Exception {
        var ledger = ledger("a");
        var o = MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofMillis(20)).withJitterFraction(0);
        var w = worker(ledger, q -> MutationReconciliationVerdict.notApplied("gone"), o, Clock.systemUTC());
        w.start();
        assertThrows(IllegalStateException.class, w::start);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (w.status().passes() < 2 && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(w.status().passes() >= 2);
        assertEquals(MutationExecutionState.ABORTED, ledger.find("t", "s", "a").orElseThrow().state());
        assertTrue(w.status().running());
        w.close();
        assertFalse(w.status().running());
    }

    @Test
    void aDisabledWorkerNeverStarts() {
        var w = worker(ledger("a"), q -> MutationReconciliationVerdict.notApplied("gone"),
                opts().withEnabled(false), new MovableClock());
        w.start();
        assertFalse(w.status().running());
        w.close();
    }

    @Test
    void theBackgroundLoopSurvivesAFailingLedgerAndRecovers() throws Exception {
        var failing = new java.util.concurrent.atomic.AtomicBoolean(true);
        var ledger = new InMemoryMutationExecutionLedger() {
            @Override public List<MutationExecutionRecord> listUnresolved(int limit) {
                if (failing.get()) throw new IllegalStateException("ledger unreachable");
                return super.listUnresolved(limit);
            }
        };
        var o = MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofMillis(10)).withJitterFraction(0);
        try (var w = worker(ledger, q -> MutationReconciliationVerdict.notApplied("gone"), o, Clock.systemUTC())) {
            w.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (w.status().failedPasses() < 2 && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(w.status().failedPasses() >= 2);
            assertEquals("IllegalStateException", w.status().lastFailureType());
            failing.set(false);
            while (w.status().consecutiveFailedPasses() != 0 && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(0, w.status().consecutiveFailedPasses());
        }
    }

    @Test
    void invalidOptionsAreRejected() {
        var d = MutationRecoveryWorkerOptions.defaults();
        assertThrows(IllegalArgumentException.class, () -> d.withBatchSize(0));
        assertThrows(IllegalArgumentException.class, () -> d.withMaxConcurrency(0));
        assertThrows(IllegalArgumentException.class, () -> d.withPollInterval(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> d.withJitterFraction(1.5));
        assertThrows(IllegalArgumentException.class, () -> d.withMaxRecordBackoff(Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> d.withBatchSize(2_000));
    }
}
