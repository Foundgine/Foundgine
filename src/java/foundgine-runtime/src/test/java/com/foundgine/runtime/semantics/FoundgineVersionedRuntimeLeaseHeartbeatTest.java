package com.foundgine.runtime.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Automatic renewal, local validity window and loss signalling of a distributed version lease. */
class FoundgineVersionedRuntimeLeaseHeartbeatTest {
    private static FoundgineVersionedRuntimeLease lease(java.util.function.BooleanSupplier renew, Runnable release, long validityMs, long intervalMs) {
        return new FoundgineVersionedRuntimeLease(null, "id", release, 5, renew, Duration.ofMillis(validityMs), Duration.ofMillis(intervalMs), System::nanoTime, System.nanoTime());
    }

    @Test void renewsAutomaticallyUntilClosedAndReleasesOnce() throws Exception {
        var renewals = new AtomicInteger(); var releases = new AtomicInteger();
        var l = lease(() -> { renewals.incrementAndGet(); return true; }, releases::incrementAndGet, 300, 50);
        Thread.sleep(900);
        assertTrue(renewals.get() >= 8);
        assertTrue(l.isHeld());
        l.close(); l.close();
        int after = renewals.get(); Thread.sleep(200);
        assertEquals(1, releases.get());
        assertTrue(renewals.get() <= after + 1);
        assertFalse(l.isHeld());
    }

    @Test void aRefusedRenewalLosesTheLeaseAndCompletesTheSignal() throws Exception {
        var refuse = new AtomicBoolean();
        var l = lease(() -> !refuse.get(), () -> { }, 300, 40);
        refuse.set(true);
        l.lostSignal().get(2, TimeUnit.SECONDS);
        assertFalse(l.isHeld());
        assertFalse(l.renew());
        assertThrows(IllegalStateException.class, l::throwIfLost);
        l.close();
    }

    @Test void aTransientFailureInsideTheWindowIsToleratedButALongOutageLosesTheLease() throws Exception {
        var down = new AtomicBoolean();
        var l = lease(() -> { if (down.get()) throw new IllegalStateException("down"); return true; }, () -> { }, 400, 60);
        Thread.sleep(100); down.set(true); Thread.sleep(150);
        assertTrue(l.isHeld());
        l.lostSignal().get(2, TimeUnit.SECONDS);
        assertFalse(l.isHeld());
        l.close();
    }

    @Test void aHungRenewalIsCoveredByTheWatchdog() throws Exception {
        var hang = new CountDownLatch(1); var first = new AtomicBoolean(true);
        var l = lease(() -> { if (first.getAndSet(false)) return true; try { hang.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return true; }, () -> { }, 250, 50);
        l.lostSignal().get(2, TimeUnit.SECONDS);
        assertFalse(l.isHeld());
        hang.countDown(); l.close();
    }

    @Test void anExplicitRenewStillPropagatesCoordinatorFailures() {
        var l = lease(() -> { throw new IllegalStateException("boom"); }, () -> { }, 5000, 2500);
        assertThrows(IllegalStateException.class, l::renew);
        l.close();
    }

    @Test void aLeaseWithoutAHeartbeatStartsNoThreadAndRenewsManually() throws Exception {
        var calls = new AtomicInteger();
        var l = new FoundgineVersionedRuntimeLease(null, "id", () -> { }, 1, () -> { calls.incrementAndGet(); return true; });
        Thread.sleep(100);
        assertEquals(0, calls.get());
        assertTrue(l.isHeld()); assertTrue(l.renew()); assertEquals(1, calls.get());
        l.close();
    }

    @Test void rejectsAnIntervalThatIsNotShorterThanTheValidity() {
        assertThrows(IllegalArgumentException.class, () -> lease(() -> true, () -> { }, 100, 100));
    }
}
