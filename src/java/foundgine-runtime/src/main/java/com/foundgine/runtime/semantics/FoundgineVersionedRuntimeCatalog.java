package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Lazily creates one immutable execution engine per model registration.
 *
 * <p>Local state (engines, in-flight counts, the local lifecycle state) is guarded by one lock, which is <b>never held
 * across a call to the lifecycle coordinator</b>: a slow or unreachable Redis/PostgreSQL must not stall resolution of
 * every other version. When a coordinator is configured it is the single source of truth for lifecycle state, epochs
 * and lease counts; the local state only keeps this process from admitting work the coordinator has not yet closed and
 * converges to the coordinator's state. Without a coordinator, resolution and lifecycle transitions are serialized by
 * the lock, so no new engine can be admitted after {@link #beginRetirement(String)} returns.
 */
public final class FoundgineVersionedRuntimeCatalog implements IFoundgineVersionedRuntimeCatalog {
    private final IFoundgineModelCatalog models;
    private final Function<FoundgineModelRegistration, IFoundgine> factory;
    private final Object gate = new Object();
    private final Map<String, IFoundgine> engines = new HashMap<>();
    private final Map<String, FoundgineModelLifecycleState> states = new HashMap<>();
    private final Map<String, Integer> inFlight = new HashMap<>();
    private final List<Consumer<String>> retirementCleanups = new ArrayList<>();
    private final IFoundgineVersionLifecycleCoordinator coordinator;
    private final java.time.Duration distributedLeaseDuration;
    private final BiConsumer<String, Exception> onLeaseReleaseFailure;
    private final java.time.Duration heartbeatInterval;

    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models,
            Function<FoundgineModelRegistration, IFoundgine> factory) { this(models, factory, null, java.time.Duration.ofMinutes(2), null); }

    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models, Function<FoundgineModelRegistration, IFoundgine> factory,
            IFoundgineVersionLifecycleCoordinator coordinator, java.time.Duration distributedLeaseDuration) {
        this(models, factory, coordinator, distributedLeaseDuration, null);
    }

    /**
     * @param onLeaseReleaseFailure called with the version label and the failure when releasing a distributed lease
     *     fails (may be null). Releasing is best effort: the lease expires on the coordinator's clock, so a failed
     *     release only delays retirement and never fails the caller's {@code close()}. Exceptions thrown by the callback
     *     are ignored.
     */
    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models, Function<FoundgineModelRegistration, IFoundgine> factory,
            IFoundgineVersionLifecycleCoordinator coordinator, java.time.Duration distributedLeaseDuration,
            BiConsumer<String, Exception> onLeaseReleaseFailure) {
        this(models, factory, coordinator, distributedLeaseDuration, onLeaseReleaseFailure, null);
    }

    /**
     * @param heartbeatInterval how often a held distributed lease is renewed automatically. {@code null} (the default)
     *     uses one third of {@code distributedLeaseDuration}; {@link java.time.Duration#ZERO} disables the heartbeat
     *     (callers must then call {@code lease.renew()} themselves); otherwise it must be shorter than the lease
     *     duration. Ignored without a coordinator.
     */
    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models, Function<FoundgineModelRegistration, IFoundgine> factory,
            IFoundgineVersionLifecycleCoordinator coordinator, java.time.Duration distributedLeaseDuration,
            BiConsumer<String, Exception> onLeaseReleaseFailure, java.time.Duration heartbeatInterval) {
        this.models = Objects.requireNonNull(models, "models");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.coordinator = coordinator;
        this.onLeaseReleaseFailure = onLeaseReleaseFailure;
        this.distributedLeaseDuration = Objects.requireNonNull(distributedLeaseDuration, "distributedLeaseDuration");
        if (distributedLeaseDuration.isZero() || distributedLeaseDuration.isNegative()) throw new IllegalArgumentException("Lease duration must be positive.");
        if (heartbeatInterval != null && (heartbeatInterval.isNegative()
                || (!heartbeatInterval.isZero() && heartbeatInterval.compareTo(distributedLeaseDuration) >= 0)))
            throw new IllegalArgumentException("Heartbeat interval must be zero (disabled) or positive and shorter than the lease duration.");
        this.heartbeatInterval = heartbeatInterval != null ? heartbeatInterval : distributedLeaseDuration.dividedBy(3);
        for (String label : models.labels()) { states.put(label, FoundgineModelLifecycleState.ACTIVE); inFlight.put(label, 0); }
    }

    @Override public IFoundgine get(String label) {
        FoundgineModelRegistration registration = models.get(label);
        ensureCoordinatorActive(registration.label());
        synchronized (gate) {
            ensureLocallyActive(registration.label());
            return getOrCreateEngine(registration);
        }
    }

    @Override public IFoundgine getDefault() { return get(models.defaultLabel()); }

    @Override public FoundgineVersionedRuntimeLease acquire(String label) {
        FoundgineModelRegistration registration = models.get(label);
        String key = registration.label();
        IFoundgine engine;
        synchronized (gate) {
            ensureLocallyActive(key);
            engine = getOrCreateEngine(registration);
            // Reserve the slot before leaving the lock so a concurrent completeRetirement cannot close the engine
            // while the distributed lease is still being acquired.
            inFlight.put(key, Math.addExact(inFlight.get(key), 1));
        }
        String leaseId = UUID.randomUUID().toString();
        long acquireStarted = System.nanoTime(); // before the call, so the local validity window never outlives the lease
        long epoch;
        try {
            // The coordinator admits atomically (it rejects a version that is not ACTIVE) and runs outside the lock.
            epoch = coordinator == null ? 0L : coordinator.acquireLease(key, leaseId, distributedLeaseDuration);
        } catch (RuntimeException | Error failure) {
            release(key);
            throw failure;
        }
        final long leaseEpoch = epoch;
        boolean heartbeat = coordinator != null && !heartbeatInterval.isZero();
        return new FoundgineVersionedRuntimeLease(engine, leaseId, () -> releaseLease(key, leaseId, leaseEpoch),
                leaseEpoch, coordinator == null ? () -> true : () -> coordinator.renewLease(key, leaseId, leaseEpoch, distributedLeaseDuration),
                heartbeat ? distributedLeaseDuration : java.time.Duration.ZERO, heartbeat ? heartbeatInterval : java.time.Duration.ZERO,
                System::nanoTime, acquireStarted);
    }

    @Override public FoundgineVersionedRuntimeLease acquireDefault() { return acquire(models.defaultLabel()); }

    private void releaseLease(String key, String leaseId, long epoch) {
        try {
            if (coordinator != null) coordinator.releaseLease(key, leaseId, epoch);
        } catch (RuntimeException failure) {
            reportReleaseFailure(key, failure);
        } finally {
            release(key);
        }
    }

    private void reportReleaseFailure(String key, Exception failure) {
        try { if (onLeaseReleaseFailure != null) onLeaseReleaseFailure.accept(key, failure); }
        catch (RuntimeException ignored) { /* a failing diagnostics callback must not fail close() */ }
    }

    private void release(String key) {
        synchronized (gate) {
            int count = inFlight.get(key);
            if (count <= 0) throw new IllegalStateException("Version execution lease accounting underflow.");
            inFlight.put(key, count - 1);
        }
    }

    @Override public int getInFlightCount(String label) {
        String key = models.get(label).label();
        if (coordinator != null) return coordinator.getSnapshot(key).activeLeaseCount();
        synchronized (gate) { return inFlight.get(key); }
    }

    @Override public FoundgineModelLifecycleState getLifecycleState(String label) {
        String key = models.get(label).label();
        if (coordinator != null) return coordinator.getSnapshot(key).state();
        synchronized (gate) { return states.get(key); }
    }

    @Override public void beginRetirement(String label) {
        String key = models.get(label).label();
        if (coordinator != null) {
            // The coordinator decides, whichever replica asks first. beginRetirement is idempotent there and returns
            // the current epoch when retirement is already under way.
            if (coordinator.getSnapshot(key).state() == FoundgineModelLifecycleState.RETIRED) throw alreadyRetired(key);
            coordinator.beginRetirement(key);
        }
        synchronized (gate) {
            FoundgineModelLifecycleState state = states.get(key);
            if (state == FoundgineModelLifecycleState.RETIRED) throw alreadyRetired(key);
            if (state == FoundgineModelLifecycleState.ACTIVE) states.put(key, FoundgineModelLifecycleState.RETIRING);
        }
    }

    @Override public void registerRetirementCleanup(Consumer<String> cleanup) {
        Objects.requireNonNull(cleanup, "cleanup");
        synchronized (gate) { retirementCleanups.add(cleanup); }
    }

    @Override public void completeRetirement(String label) {
        String key = models.get(label).label();

        if (coordinator == null) {
            synchronized (gate) {
                FoundgineModelLifecycleState state = states.get(key);
                if (state == FoundgineModelLifecycleState.ACTIVE) throw mustBeginRetirement(key);
                if (state == FoundgineModelLifecycleState.RETIRED) return;
                if (inFlight.get(key) != 0) throw stillInFlight(key);
                releaseLocalResources(key);
                states.put(key, FoundgineModelLifecycleState.RETIRED);
            }
            return;
        }

        // Coordinator mode. Read the authoritative state first (outside the lock). A replica that did not start the
        // retirement itself still completes it: the epoch comes from the snapshot, not from local bookkeeping.
        FoundgineVersionLifecycleSnapshot snapshot = coordinator.getSnapshot(key);
        if (snapshot.state() == FoundgineModelLifecycleState.ACTIVE) throw mustBeginRetirement(key);

        synchronized (gate) {
            if (states.get(key) == FoundgineModelLifecycleState.RETIRED) return;
            // Converge local admission with the cluster state so nothing new starts here while we close.
            if (states.get(key) == FoundgineModelLifecycleState.ACTIVE) states.put(key, FoundgineModelLifecycleState.RETIRING);
            if (inFlight.get(key) != 0) throw stillInFlight(key);
            if (snapshot.state() == FoundgineModelLifecycleState.RETIRED) {
                // Another replica already completed retirement: release only what this process owns.
                releaseLocalResources(key);
                states.put(key, FoundgineModelLifecycleState.RETIRED);
                return;
            }
            if (snapshot.activeLeaseCount() != 0)
                throw new IllegalStateException("Semantic model '" + key + "' still has distributed execution leases.");
            // Keep the release in RETIRING if closing fails so operators can retry safely.
            releaseLocalResources(key);
        }

        // The coordinator re-checks the lease count and the epoch atomically.
        coordinator.completeRetirement(key, snapshot.fencingEpoch());
        synchronized (gate) { states.put(key, FoundgineModelLifecycleState.RETIRED); }
    }

    // Caller holds the lock. No coordinator calls in here.
    private void releaseLocalResources(String key) {
        // Dependent catalogs (for example mutation engines) release their version-owned resources first.
        for (var cleanup : retirementCleanups) cleanup.accept(key);
        IFoundgine engine = engines.get(key);
        if (engine instanceof AutoCloseable closeable) {
            try { closeable.close(); }
            catch (Exception failure) {
                throw new IllegalStateException("Failed to dispose runtime resources for semantic model '" + key + "'.", failure);
            }
        }
        engines.remove(key);
    }

    // Caller holds the lock.
    private IFoundgine getOrCreateEngine(FoundgineModelRegistration registration) {
        IFoundgine existing = engines.get(registration.label());
        if (existing != null) return existing;
        IFoundgine created = Objects.requireNonNull(factory.apply(registration), "factory result");
        engines.put(registration.label(), created);
        return created;
    }

    // Remote check, never called under the lock.
    private void ensureCoordinatorActive(String label) {
        if (coordinator == null) return;
        FoundgineModelLifecycleState state = coordinator.getSnapshot(label).state();
        if (state != FoundgineModelLifecycleState.ACTIVE) throw notActive(label, state);
    }

    // Caller holds the lock.
    private void ensureLocallyActive(String label) {
        FoundgineModelLifecycleState state = states.get(label);
        if (state != FoundgineModelLifecycleState.ACTIVE) throw notActive(label, state);
    }

    private static IllegalStateException notActive(String label, FoundgineModelLifecycleState state) {
        return new IllegalStateException("Semantic model '" + label + "' is " + state.name().toLowerCase(Locale.ROOT)
                + " and cannot accept new runtime resolutions.");
    }
    private static IllegalStateException alreadyRetired(String key) { return new IllegalStateException("Semantic model '" + key + "' is already retired."); }
    private static IllegalStateException mustBeginRetirement(String key) {
        return new IllegalStateException("Semantic model '" + key + "' must enter retirement before it can be retired.");
    }
    private static IllegalStateException stillInFlight(String key) { return new IllegalStateException("Semantic model '" + key + "' still has in-flight execution(s)."); }
}
