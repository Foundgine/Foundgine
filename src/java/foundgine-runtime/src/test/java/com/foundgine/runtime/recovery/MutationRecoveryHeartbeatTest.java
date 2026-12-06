package com.foundgine.runtime.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Continuous lease heartbeat and ownership-loss handling for mutation recovery. */
class MutationRecoveryHeartbeatTest {
    private static final Instant T0 = Instant.parse("2026-01-02T03:04:05Z");
    private static final Clock NOW = Clock.fixed(T0.plus(Duration.ofHours(1)), ZoneOffset.UTC);
    // Short timings: lease 600 ms, heartbeat every 100 ms, ownership assumed lost 100 ms before expiry.
    private static final MutationRecoveryLeaseOptions FAST = new MutationRecoveryLeaseOptions(
            Duration.ofMillis(600), Duration.ofMillis(100), Duration.ofMillis(100), Duration.ofMillis(50));

    /** In-memory ledger with a fenced lease store whose behaviour tests can steer. */
    private static final class LeaseLedger extends InMemoryMutationExecutionLedger implements IMutationRecoveryLeaseStore {
        final AtomicInteger renewals = new AtomicInteger();
        final AtomicInteger fencedUpdates = new AtomicInteger();
        volatile boolean refuseRenewals;
        volatile boolean failRenewals;
        private long epoch;
        private String owner;
        private long expiresNanos;

        @Override
        public synchronized Optional<RecoveryLease> tryAcquireRecoveryLease(String requestId, String ownerId, Duration d) {
            if (owner != null && System.nanoTime() < expiresNanos) return Optional.empty();
            owner = ownerId;
            epoch++;
            expiresNanos = System.nanoTime() + d.toNanos();
            return Optional.of(new RecoveryLease(requestId, ownerId, epoch, Instant.now().plus(d)));
        }

        @Override
        public synchronized Optional<RecoveryLease> tryRenewRecoveryLease(RecoveryLease l, Duration d) {
            renewals.incrementAndGet();
            if (failRenewals) throw new IllegalStateException("ledger unreachable");
            if (refuseRenewals || !l.ownerId().equals(owner) || l.epoch() != epoch || System.nanoTime() >= expiresNanos)
                return Optional.empty();
            expiresNanos = System.nanoTime() + d.toNanos();
            return Optional.of(new RecoveryLease(l.requestId(), l.ownerId(), l.epoch(), Instant.now().plus(d)));
        }

        @Override
        public synchronized void releaseRecoveryLease(RecoveryLease l) {
            if (l.ownerId().equals(owner) && l.epoch() == epoch) expiresNanos = System.nanoTime();
        }

        @Override
        public synchronized Optional<MutationExecutionRecord> tryUpdateWithRecoveryLease(long expectedVersion,
                MutationExecutionRecord updated, RecoveryLease l) {
            if (!l.ownerId().equals(owner) || l.epoch() != epoch || System.nanoTime() >= expiresNanos)
                return Optional.empty(); // the same fence the PostgreSQL ledger applies in SQL
            fencedUpdates.incrementAndGet();
            return tryUpdate(expectedVersion, updated);
        }
    }

    private static MutationExecutionRecord started(String key) {
        var receipt = new ExecutionReceipt("r-1", "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
                T0, T0, List.of(1), List.of("write"), "pending", null, null, null, null, null, null);
        return new MutationExecutionRecord("t", "s", key, "r-1", "plan", "corr-1", MutationExecutionState.STARTED, 1,
                0, T0, T0, T0.plusSeconds(60), receipt, List.of(), false, null);
    }

    private static LeaseLedger seeded() {
        var ledger = new LeaseLedger();
        ledger.tryCreate(started("k1"));
        return ledger;
    }

    private static MutationRecovery recovery(LeaseLedger ledger, com.foundgine.core.execution.mutation.IMutationReconciler r) {
        return new MutationRecovery(ledger, r, new InMemoryAuditLog(), NOW, FAST);
    }

    @Test
    void leaseIsHeldContinuouslyThroughALongProviderReconciliation() {
        var ledger = seeded();
        // Takes 2.5x the lease duration; without a heartbeat the fenced settlement below would be refused.
        var report = recovery(ledger, q -> {
            sleep(1500);
            return MutationReconciliationVerdict.notApplied("tombstoned");
        }).reconcile("t", "s", "k1");
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome());
        assertTrue(ledger.renewals.get() >= 5, "heartbeat renewals: " + ledger.renewals.get());
        assertTrue(ledger.fencedUpdates.get() >= 2); // STARTED -> IN_DOUBT and IN_DOUBT -> ABORTED
    }

    @Test
    void lostOwnershipStopsTheProviderCallAndNeverSettles() throws Exception {
        var ledger = seeded();
        var interrupted = new CountDownLatch(1);
        var returned = new AtomicBoolean();
        var report = recovery(ledger, q -> {
            ledger.refuseRenewals = true; // another worker took over while the provider is working
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            returned.set(true);
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", "k1");

        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertEquals(MutationRecovery.OWNERSHIP_LOST_DETAIL, report.detail());
        assertTrue(interrupted.await(2, TimeUnit.SECONDS), "provider call must be interrupted");
        // Only the STARTED -> IN_DOUBT transition happened before the loss; the verdict was never applied.
        assertEquals(MutationExecutionState.IN_DOUBT, ledger.find("t", "s", "k1").orElseThrow().state());
    }

    @Test
    void aVerdictThatArrivesAfterOwnershipWasLostIsDiscarded() {
        var ledger = seeded();
        var report = recovery(ledger, q -> {
            ledger.refuseRenewals = true;
            // Ignores the interrupt and still answers "applied" after the lease validity window has passed.
            long end = System.nanoTime() + Duration.ofMillis(800).toNanos();
            while (System.nanoTime() < end) Thread.onSpinWait();
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", "k1");
        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertEquals(MutationExecutionState.IN_DOUBT, ledger.find("t", "s", "k1").orElseThrow().state());
    }

    @Test
    void unreachableLedgerEndsOwnershipOnceTheValidityWindowPasses() {
        var ledger = seeded();
        var report = recovery(ledger, q -> {
            ledger.failRenewals = true; // renewals throw: ownership cannot be proven
            sleep(5_000);
            return MutationReconciliationVerdict.applied("evidence");
        }).reconcile("t", "s", "k1");
        assertEquals(MutationReconciliationReport.Outcome.IN_PROGRESS, report.outcome());
        assertEquals(MutationRecovery.OWNERSHIP_LOST_DETAIL, report.detail());
    }

    @Test
    void aSecondWorkerCannotAcquireWhileTheHeartbeatKeepsTheLease() {
        var ledger = seeded();
        var competing = new AtomicBoolean(true);
        var report = recovery(ledger, q -> {
            sleep(900); // longer than the lease duration
            competing.set(ledger.tryAcquireRecoveryLease("r-1", "other", Duration.ofMillis(600)).isPresent());
            return MutationReconciliationVerdict.notApplied("tombstoned");
        }).reconcile("t", "s", "k1");
        assertEquals(MutationReconciliationReport.Outcome.ABORTED, report.outcome());
        assertFalse(competing.get());
    }

    @Test
    void heartbeatStopsAfterClose() throws Exception {
        var ledger = seeded();
        var lease = ledger.tryAcquireRecoveryLease("r-1", "me", FAST.duration()).orElseThrow();
        var hb = new MutationRecoveryLeaseHeartbeat(ledger, lease, FAST);
        hb.start();
        Thread.sleep(350);
        hb.close();
        int after = ledger.renewals.get();
        Thread.sleep(300);
        assertEquals(after, ledger.renewals.get());
        assertTrue(after >= 2);
    }

    @Test
    void invalidTimingIsRejected() {
        try {
            new MutationRecoveryLeaseOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(10));
            throw new AssertionError("heartbeat interval must be shorter than duration minus margin");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
