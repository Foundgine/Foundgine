package com.foundgine.runtime.recovery;

import com.foundgine.runtime.IFoundgineMutations;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleSupplier;

/**
 * Drives {@link MutationRecovery} on a schedule. It depends only on the provider-independent recovery API: listing
 * unresolved executions and reconciling each one. Mutual exclusion between replicas is decided per execution by the
 * distributed lease inside {@link MutationRecovery#reconcile}, so any number of workers can run safely.
 */
public final class MutationRecoveryWorker implements AutoCloseable {
    /** Result of one recovery pass. */
    public record PassResult(int listed, int attempted, int committed, int aborted, int inProgress, int unresolved,
            int notFound, int failed, int unroutable) {}

    /** Cumulative counters of a worker. */
    public record Status(long passes, long failedPasses, long committed, long aborted, long inProgress,
            long unresolved, long recordFailures, int consecutiveFailedPasses, Instant lastPassAt,
            String lastFailureType, boolean running, long unroutable) {}

    private record Deferral(Instant notBefore, int streak) {}

    private final MutationRecoveryRouter router;
    private final MutationRecoveryWorkerOptions options;
    private final Clock clock;
    private final DoubleSupplier random;
    private final Map<String, Deferral> deferred = new HashMap<>();

    private final AtomicLong passes = new AtomicLong(), failedPasses = new AtomicLong(), committed = new AtomicLong(),
            aborted = new AtomicLong(), inProgress = new AtomicLong(), unresolved = new AtomicLong(),
            recordFailures = new AtomicLong(), unroutable = new AtomicLong();
    private final AtomicInteger consecutiveFailedPasses = new AtomicInteger();
    private final AtomicReference<Instant> lastPassAt = new AtomicReference<>();
    private final AtomicReference<String> lastFailureType = new AtomicReference<>();
    private volatile Thread loop;

    public MutationRecoveryWorker(MutationRecovery recovery, MutationRecoveryWorkerOptions options) {
        this(recovery, options, Clock.systemUTC(), () -> ThreadLocalRandom.current().nextDouble());
    }

    public MutationRecoveryWorker(MutationRecovery recovery, MutationRecoveryWorkerOptions options, Clock clock,
            DoubleSupplier random) {
        this(MutationRecoveryRouter.single(Objects.requireNonNull(recovery, "recovery")), options, clock, random);
    }

    /** Recovers executions of several model versions: each record goes to the engine of the version that wrote it. */
    public MutationRecoveryWorker(MutationRecoveryRouter router, MutationRecoveryWorkerOptions options, Clock clock,
            DoubleSupplier random) {
        this.router = Objects.requireNonNull(router, "router");
        this.options = options != null ? options : MutationRecoveryWorkerOptions.defaults();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
    }

    /** Creates a worker for the engine's recovery, or empty when the engine has no execution ledger. */
    public static Optional<MutationRecoveryWorker> create(IFoundgineMutations mutations,
            MutationRecoveryWorkerOptions options) {
        Objects.requireNonNull(mutations, "mutations");
        return mutations.recovery().map(r -> new MutationRecoveryWorker(r, options));
    }

    public Status status() {
        Thread t = loop;
        return new Status(passes.get(), failedPasses.get(), committed.get(), aborted.get(), inProgress.get(),
                unresolved.get(), recordFailures.get(), consecutiveFailedPasses.get(), lastPassAt.get(),
                lastFailureType.get(), t != null && t.isAlive(), unroutable.get());
    }

    /**
     * One pass: reads unresolved executions oldest first, skips records deferred after an inconclusive attempt, and
     * reconciles up to {@code batchSize} of them with bounded concurrency. A record that throws is counted and
     * deferred; it never stops the rest of the pass. Throws when the ledger cannot be listed.
     */
    public PassResult runOnce() throws InterruptedException {
        Instant now = clock.instant();
        int deferredCount;
        synchronized (deferred) { deferredCount = deferred.size(); }
        int scan = Math.min(options.maxScan(), options.batchSize() + deferredCount);
        List<MutationExecutionRecord> listed = router.listUnresolved(scan);

        List<MutationExecutionRecord> work = new ArrayList<>();
        synchronized (deferred) {
            var live = new HashSet<String>();
            for (var r : listed) live.add(r.requestId());
            deferred.keySet().removeIf(k -> !live.contains(k));
            for (var rec : listed) {
                if (work.size() == options.batchSize()) break;
                Deferral d = deferred.get(rec.requestId());
                if (d != null && now.isBefore(d.notBefore())) continue;
                work.add(rec);
            }
        }

        var committedN = new AtomicInteger();
        var abortedN = new AtomicInteger();
        var inProgressN = new AtomicInteger();
        var unresolvedN = new AtomicInteger();
        var notFoundN = new AtomicInteger();
        var failedN = new AtomicInteger();
        var unroutableN = new AtomicInteger();
        var permits = new Semaphore(options.maxConcurrency());
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
          try {
            for (var rec : work) {
                permits.acquire();
                futures.add(pool.submit(() -> {
                    try (var route = router.route(rec)) {
                        if (route == null) {
                            // No engine may reconcile it (unknown, retired or changed version): never ask another version's provider.
                            unroutableN.incrementAndGet();
                            deferWithBackoff(rec);
                            return;
                        }
                        var report = route.recovery().reconcile(rec.tenant(), rec.subject(), rec.idempotencyKey(),
                                rec.semanticVersion(), rec.contractFingerprint());
                        switch (report.outcome()) {
                            case COMMITTED -> { committedN.incrementAndGet(); clear(rec); }
                            case ABORTED -> { abortedN.incrementAndGet(); clear(rec); }
                            case NOT_FOUND -> { notFoundN.incrementAndGet(); clear(rec); }
                            case IN_PROGRESS -> { inProgressN.incrementAndGet(); defer(rec, options.pollInterval(), 0); }
                            default -> { unresolvedN.incrementAndGet(); deferWithBackoff(rec); }
                        }
                    } catch (RuntimeException e) {
                        failedN.incrementAndGet();
                        lastFailureType.set(e.getClass().getSimpleName());
                        deferWithBackoff(rec);
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (var f : futures) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof Error err) throw err;
                }
            }
          } catch (InterruptedException stopping) {
            // The interrupt was consumed here, so the pool's own close() would wait for the provider calls to finish.
            // Cancel them explicitly: each reconciliation stops its provider call and releases its lease.
            for (var f : futures) f.cancel(true);
            throw stopping;
          }
        }
        committed.addAndGet(committedN.get());
        aborted.addAndGet(abortedN.get());
        inProgress.addAndGet(inProgressN.get());
        unresolved.addAndGet(unresolvedN.get());
        recordFailures.addAndGet(failedN.get());
        unroutable.addAndGet(unroutableN.get());
        return new PassResult(listed.size(), work.size(), committedN.get(), abortedN.get(), inProgressN.get(),
                unresolvedN.get(), notFoundN.get(), failedN.get(), unroutableN.get());
    }

    /** Starts the background loop on a virtual thread. Calling it twice is an error. */
    public synchronized void start() {
        if (!options.enabled()) return;
        if (loop != null) throw new IllegalStateException("The recovery worker is already running.");
        loop = Thread.ofVirtual().name("foundgine-recovery-worker").start(this::run);
    }

    private void run() {
        try {
            sleep(jitter(options.pollInterval())); // spread the first pass across replicas
            while (!Thread.currentThread().isInterrupted()) {
                Duration wait;
                try {
                    PassResult pass = runOnce();
                    passes.incrementAndGet();
                    lastPassAt.set(clock.instant());
                    consecutiveFailedPasses.set(0);
                    // A full batch means there is probably more to do: continue immediately.
                    wait = pass.attempted() >= options.batchSize() ? Duration.ZERO : jitter(options.pollInterval());
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    failedPasses.incrementAndGet();
                    lastFailureType.set(e.getClass().getSimpleName());
                    int streak = consecutiveFailedPasses.incrementAndGet();
                    wait = jitter(backoff(options.pollInterval(), streak, options.maxFailureBackoff()));
                }
                if (!wait.isZero()) sleep(wait);
            }
        } catch (InterruptedException stopping) {
            // stopping
        }
    }

    /** Stops the loop. Reconciliations in flight are interrupted and release their leases. */
    @Override
    public void close() {
        Thread t;
        synchronized (this) { t = loop; }
        if (t == null) return;
        t.interrupt();
        try {
            t.join(Duration.ofSeconds(30));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void clear(MutationExecutionRecord rec) {
        synchronized (deferred) { deferred.remove(rec.requestId()); }
    }

    private void defer(MutationExecutionRecord rec, Duration delay, int streak) {
        synchronized (deferred) { deferred.put(rec.requestId(), new Deferral(clock.instant().plus(delay), streak)); }
    }

    private void deferWithBackoff(MutationExecutionRecord rec) {
        synchronized (deferred) {
            Deferral d = deferred.get(rec.requestId());
            int streak = d == null ? 1 : d.streak() + 1;
            deferred.put(rec.requestId(), new Deferral(
                    clock.instant().plus(backoff(options.pollInterval(), streak, options.maxRecordBackoff())), streak));
        }
    }

    /** Deterministic exponential backoff: base * 2^(attempt-1), capped at max. */
    public static Duration backoff(Duration base, int attempt, Duration max) {
        double millis = base.toMillis() * Math.pow(2, Math.max(0, Math.min(30, attempt - 1)));
        return millis >= max.toMillis() ? max : Duration.ofMillis((long) millis);
    }

    private Duration jitter(Duration value) {
        double spread = (random.getAsDouble() * 2 - 1) * options.jitterFraction();
        return Duration.ofMillis(Math.max(1, (long) (value.toMillis() * (1 + spread))));
    }

    private static void sleep(Duration d) throws InterruptedException {
        Thread.sleep(d);
    }
}
