package com.foundgine.runtime.recovery;

import com.foundgine.runtime.recovery.IMutationRecoveryLeaseStore.RecoveryLease;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Keeps one {@link RecoveryLease} alive for the whole time recovery work runs, independent of what that work is doing
 * (for example a long provider reconciliation). Ownership is lost, and {@link #lostSignal()} completes, when the ledger
 * refuses a renewal or when no renewal has been confirmed within the lease's local validity window (a watchdog covers
 * renewal calls that hang). Loss is final. The ledger still fences every write by owner, epoch and unexpired lease, so
 * this class only decides when to stop, never whether a write is allowed.
 */
public final class MutationRecoveryLeaseHeartbeat implements AutoCloseable {
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "foundgine-recovery-lease-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final IMutationRecoveryLeaseStore store;
    private final MutationRecoveryLeaseOptions options;
    private final LongSupplier nanoClock;
    private final CompletableFuture<Void> lost = new CompletableFuture<>();
    private final ReentrantLock renewLock = new ReentrantLock();
    private final Object gate = new Object();
    private RecoveryLease lease;
    private long validFromNanos;
    private String lostReason;
    private boolean isLost;
    private boolean closed;
    private ScheduledFuture<?> watchdogTask;
    private Thread loop;
    private volatile boolean renewFailing;

    /**
     * @param acquireStartedNanos {@code nanoClock} reading taken <i>before</i> the acquire call started, so the local
     *                            validity window never outlives the lease
     */
    public MutationRecoveryLeaseHeartbeat(IMutationRecoveryLeaseStore store, RecoveryLease lease,
            MutationRecoveryLeaseOptions options, LongSupplier nanoClock, long acquireStartedNanos) {
        this.store = Objects.requireNonNull(store, "store");
        this.lease = Objects.requireNonNull(lease, "lease");
        this.options = Objects.requireNonNull(options, "options");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.validFromNanos = acquireStartedNanos;
        long remaining = options.effectiveValidity().toNanos() - (nanoClock.getAsLong() - acquireStartedNanos);
        scheduleWatchdog(Math.max(0, remaining));
    }

    public MutationRecoveryLeaseHeartbeat(IMutationRecoveryLeaseStore store, RecoveryLease lease,
            MutationRecoveryLeaseOptions options) {
        this(store, lease, options, System::nanoTime, System.nanoTime());
    }

    /** The most recently confirmed lease. Use this (not the acquired one) for fenced writes and release. */
    public RecoveryLease lease() {
        synchronized (gate) { return lease; }
    }

    /** Completes the moment ownership is lost. */
    public CompletableFuture<Void> lostSignal() { return lost; }

    public String lostReason() {
        synchronized (gate) { return lostReason; }
    }

    /**
     * True while the worker may still act as owner: no loss was recorded and the last confirmed renewal is inside its
     * local validity window. Checking this enforces the window itself, independent of timer scheduling.
     */
    public boolean isOwned() {
        long from;
        synchronized (gate) {
            if (isLost) return false;
            from = validFromNanos;
        }
        if (nanoClock.getAsLong() - from >= options.effectiveValidity().toNanos()) {
            markLost("no renewal was confirmed within the lease validity window");
            return false;
        }
        return true;
    }

    /** Starts the background renewal loop. Call once. */
    public void start() {
        synchronized (gate) {
            if (closed) throw new IllegalStateException("The heartbeat is closed.");
            if (loop != null) throw new IllegalStateException("The heartbeat is already running.");
            loop = Thread.ofVirtual().name("foundgine-recovery-lease-heartbeat").unstarted(this::run);
            loop.start();
        }
    }

    public void throwIfLost() {
        if (!isOwned()) {
            String reason = lostReason();
            throw new MutationRecoveryOwnershipLostException(reason != null ? reason : "recovery ownership was lost");
        }
    }

    /**
     * Renews immediately and returns whether ownership is still held. A transient renewal failure inside the validity
     * window counts as still owned; a definitive refusal (or an expired window) counts as lost.
     */
    public boolean confirmOwnership() {
        return renew(true);
    }

    private void run() {
        try {
            while (isOwned() && !isClosed()) {
                Duration delay = renewFailing ? options.effectiveRetryDelay() : options.effectiveHeartbeatInterval();
                Thread.sleep(delay);
                renew(false);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            markLost("heartbeat failed: " + e.getClass().getSimpleName()); // fail closed
        }
    }

    private boolean isClosed() {
        synchronized (gate) { return closed; }
    }

    private boolean renew(boolean caller) {
        try {
            if (caller) {
                long wait = Math.max(1, options.effectiveValidity().toNanos()
                        - (nanoClock.getAsLong() - validFromSnapshot()));
                if (!renewLock.tryLock(wait, TimeUnit.NANOSECONDS)) return isOwned();
            } else {
                renewLock.lockInterruptibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return isOwned();
        }
        try {
            if (!isOwned()) return false;
            RecoveryLease current = lease();
            long started = nanoClock.getAsLong();
            Optional<RecoveryLease> renewed;
            try {
                renewed = store.tryRenewRecoveryLease(current, options.duration());
            } catch (RuntimeException transientFailure) {
                // Ownership cannot be proven now but is not disproven either: keep acting only while the last
                // confirmed renewal is inside its validity window.
                renewFailing = true;
                return isOwned();
            }
            if (renewed.isEmpty()) {
                markLost("the ledger no longer recognises this worker's recovery lease (expired or taken over)");
                return false;
            }
            RecoveryLease r = renewed.get();
            if (r.epoch() != current.epoch() || !Objects.equals(r.ownerId(), current.ownerId())
                    || !Objects.equals(r.requestId(), current.requestId())) {
                markLost("the ledger answered a renewal with a different lease identity");
                return false;
            }
            long remaining = options.effectiveValidity().toNanos() - (nanoClock.getAsLong() - started);
            if (remaining <= 0) {
                markLost("the renewal completed too late to extend local ownership");
                return false;
            }
            synchronized (gate) {
                if (isLost) return false;
                lease = r;
                validFromNanos = started;
            }
            renewFailing = false;
            scheduleWatchdog(remaining);
            return true;
        } finally {
            renewLock.unlock();
        }
    }

    private long validFromSnapshot() {
        synchronized (gate) { return validFromNanos; }
    }

    private void scheduleWatchdog(long delayNanos) {
        synchronized (gate) {
            if (isLost || closed) return;
            if (watchdogTask != null) watchdogTask.cancel(false);
            watchdogTask = WATCHDOG.schedule(this::onWatchdog, delayNanos, TimeUnit.NANOSECONDS);
        }
    }

    private void onWatchdog() {
        long from;
        synchronized (gate) {
            if (isLost) return;
            from = validFromNanos;
        }
        if (nanoClock.getAsLong() - from >= options.effectiveValidity().toNanos())
            markLost("no renewal was confirmed within the lease validity window");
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

    @Override
    public void close() {
        Thread t;
        synchronized (gate) {
            if (closed) return;
            closed = true;
            if (watchdogTask != null) watchdogTask.cancel(false);
            t = loop;
        }
        if (t != null) {
            t.interrupt();
            try {
                t.join(Duration.ofSeconds(1));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
