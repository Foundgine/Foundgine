package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Holds an admitted version execution until closed.
 *
 * <p>When the catalog uses a distributed coordinator the lease is kept alive automatically: a background heartbeat
 * renews it every heartbeat interval, so work that outlives the coordinator's lease duration no longer has to call
 * {@link #renew()} by hand. The lease is <i>held</i> only while the last confirmed renewal is inside its local validity
 * window (measured from before the renewal call started, so it never outlives the coordinator's lease). It is lost,
 * and {@link #lostSignal()} completes, when the coordinator refuses a renewal (expired, fenced or retired) or when no
 * renewal is confirmed within the window (a watchdog also covers renewal calls that hang). Loss is final. Protected
 * work must stop when {@link #isHeld()} turns false; the coordinator and mutation providers still fence by epoch.
 */
public final class FoundgineVersionedRuntimeLease implements AutoCloseable {
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "foundgine-version-lease-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final IFoundgine engine;
    private final Runnable release;
    private final BooleanSupplier renew;
    private final long fencingEpoch;
    private final String leaseId;
    private final AtomicBoolean closed = new AtomicBoolean();

    // Heartbeat state; validityNanos == 0 means "no heartbeat" (local leases, or the heartbeat is disabled).
    private final long validityNanos;
    private final long intervalNanos;
    private final LongSupplier nanoClock;
    private final CompletableFuture<Void> lost = new CompletableFuture<>();
    private final ReentrantLock renewLock = new ReentrantLock();
    private final Object gate = new Object();
    private long validFromNanos;
    private boolean isLost;
    private String lostReason;
    private ScheduledFuture<?> watchdogTask;
    private Thread loop;
    private volatile boolean renewFailing;

    FoundgineVersionedRuntimeLease(IFoundgine engine, Runnable release) { this(engine, "", release, 0L, () -> true); }

    FoundgineVersionedRuntimeLease(IFoundgine engine, String leaseId, Runnable release, long fencingEpoch, BooleanSupplier renew) {
        this(engine, leaseId, release, fencingEpoch, renew, Duration.ZERO, Duration.ZERO, System::nanoTime, 0L);
    }

    /**
     * @param validity            how long one confirmed renewal (or the acquisition) keeps the lease held locally; zero
     *                            disables the heartbeat
     * @param heartbeatInterval   how often the background loop renews; must be shorter than {@code validity}
     * @param acquireStartedNanos {@code nanoClock} reading taken before the acquire call started
     */
    FoundgineVersionedRuntimeLease(IFoundgine engine, String leaseId, Runnable release, long fencingEpoch, BooleanSupplier renew,
            Duration validity, Duration heartbeatInterval, LongSupplier nanoClock, long acquireStartedNanos) {
        this.engine = engine; this.leaseId = leaseId; this.release = release; this.fencingEpoch = fencingEpoch; this.renew = renew;
        this.nanoClock = nanoClock;
        this.validityNanos = validity.toNanos();
        this.intervalNanos = heartbeatInterval.toNanos();
        if (validityNanos > 0 && (intervalNanos <= 0 || intervalNanos >= validityNanos))
            throw new IllegalArgumentException("Heartbeat interval must be positive and shorter than the lease duration.");
        this.validFromNanos = acquireStartedNanos;
        if (validityNanos > 0) {
            scheduleWatchdog(Math.max(0, validityNanos - (nanoClock.getAsLong() - acquireStartedNanos)));
            loop = Thread.ofVirtual().name("foundgine-version-lease-heartbeat").unstarted(this::run);
            loop.start();
        }
    }

    public IFoundgine engine() { return engine; }
    public long fencingEpoch() { return fencingEpoch; }
    public String leaseId() { return leaseId; }

    /** True while the work may continue: not closed, not lost and (with a heartbeat) inside the validity window. */
    public boolean isHeld() {
        if (closed.get()) return false;
        if (validityNanos == 0) return true;
        long from;
        synchronized (gate) {
            if (isLost) return false;
            from = validFromNanos;
        }
        if (nanoClock.getAsLong() - from >= validityNanos) {
            markLost("no renewal was confirmed within the lease validity window");
            return false;
        }
        return true;
    }

    /** Completes the moment the lease is lost. Never completes for local (coordinator-less) leases. */
    public CompletableFuture<Void> lostSignal() { return lost; }

    /** Why the lease was lost, or null while it is not. */
    public String lostReason() { synchronized (gate) { return lostReason; } }

    /** Throws {@link IllegalStateException} when the lease is no longer held. */
    public void throwIfLost() {
        if (!isHeld()) {
            String reason = lostReason();
            throw new IllegalStateException("Version lifecycle lease is no longer held" + (reason == null ? "." : ": " + reason + "."));
        }
    }

    /**
     * Renews the distributed lease now; false means it was lost or fenced. Calling this is optional when the heartbeat
     * is running. A coordinator failure is thrown to the caller (it is not treated as loss here).
     */
    public boolean renew() {
        if (validityNanos == 0) return renew.getAsBoolean();
        return renewNow(false);
    }

    private void run() {
        try {
            while (isHeld()) {
                Thread.sleep(Duration.ofNanos(renewFailing ? Math.max(1_000_000L, intervalNanos / 4) : intervalNanos));
                renewNow(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            markLost("heartbeat failed: " + e.getClass().getSimpleName()); // fail closed
        }
    }

    private boolean renewNow(boolean background) {
        try {
            if (background) renewLock.lockInterruptibly();
            else {
                long wait = Math.max(1, validityNanos - (nanoClock.getAsLong() - validFromSnapshot()));
                if (!renewLock.tryLock(wait, TimeUnit.NANOSECONDS)) return isHeld();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return isHeld();
        }
        try {
            if (!isHeld()) return false;
            long started = nanoClock.getAsLong();
            boolean ok;
            try {
                ok = renew.getAsBoolean();
            } catch (RuntimeException failure) {
                if (!background) throw failure;
                // Ownership is neither proven nor disproven: keep going only while the last confirmed renewal is valid.
                renewFailing = true;
                return isHeld();
            }
            if (!ok) { markLost("the coordinator refused the renewal (lease expired, fenced or version retired)"); return false; }
            if (validityNanos - (nanoClock.getAsLong() - started) <= 0) { markLost("the renewal completed too late to extend the lease"); return false; }
            synchronized (gate) {
                if (isLost) return false;
                validFromNanos = started;
            }
            renewFailing = false;
            scheduleWatchdog(validityNanos - (nanoClock.getAsLong() - started));
            return true;
        } finally {
            renewLock.unlock();
        }
    }

    private long validFromSnapshot() { synchronized (gate) { return validFromNanos; } }

    private void scheduleWatchdog(long delayNanos) {
        synchronized (gate) {
            if (isLost || closed.get()) return;
            if (watchdogTask != null) watchdogTask.cancel(false);
            watchdogTask = WATCHDOG.schedule(this::onWatchdog, delayNanos, TimeUnit.NANOSECONDS);
        }
    }

    private void onWatchdog() {
        long from;
        synchronized (gate) {
            if (isLost || closed.get()) return;
            from = validFromNanos;
        }
        long remaining = validityNanos - (nanoClock.getAsLong() - from);
        if (remaining <= 0) { markLost("no renewal was confirmed within the lease validity window"); return; }
        // A timer may fire marginally early. Re-arm for the remainder: a hung renewal never reaches scheduleWatchdog.
        scheduleWatchdog(remaining);
    }

    private void markLost(String reason) {
        synchronized (gate) {
            if (isLost) return;
            isLost = true;
            lostReason = reason;
            if (watchdogTask != null) watchdogTask.cancel(false);
        }
        lost.complete(null);
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        Thread t;
        synchronized (gate) {
            if (watchdogTask != null) watchdogTask.cancel(false);
            t = loop;
        }
        if (t != null) t.interrupt(); // stop renewing before releasing so a late renewal cannot resurrect the lease
        release.run();
    }
}
