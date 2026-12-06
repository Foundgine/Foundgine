package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Lazily creates one immutable execution engine per model registration.
 * Resolution and lifecycle transitions are synchronized so no new engine can
 * be admitted after {@link #beginRetirement(String)} returns.
 */
public final class FoundgineVersionedRuntimeCatalog implements IFoundgineVersionedRuntimeCatalog {
    private final IFoundgineModelCatalog models;
    private final Function<FoundgineModelRegistration, IFoundgine> factory;
    private final Map<String, IFoundgine> engines = new HashMap<>();
    private final Map<String, FoundgineModelLifecycleState> states = new HashMap<>();
    private final Map<String, Integer> inFlight = new HashMap<>();
    private final java.util.List<java.util.function.Consumer<String>> retirementCleanups = new java.util.ArrayList<>();
    private final IFoundgineVersionLifecycleCoordinator coordinator;
    private final java.time.Duration distributedLeaseDuration;
    private final Map<String, Long> retirementEpochs = new HashMap<>();

    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models,
            Function<FoundgineModelRegistration, IFoundgine> factory) { this(models, factory, null, java.time.Duration.ofMinutes(2)); }

    public FoundgineVersionedRuntimeCatalog(
            IFoundgineModelCatalog models, Function<FoundgineModelRegistration, IFoundgine> factory,
            IFoundgineVersionLifecycleCoordinator coordinator, java.time.Duration distributedLeaseDuration) {
        this.models = Objects.requireNonNull(models, "models");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.coordinator = coordinator;
        this.distributedLeaseDuration = Objects.requireNonNull(distributedLeaseDuration, "distributedLeaseDuration");
        if (distributedLeaseDuration.isZero() || distributedLeaseDuration.isNegative()) throw new IllegalArgumentException("Lease duration must be positive.");
        for (String label : models.labels()) { states.put(label, FoundgineModelLifecycleState.ACTIVE); inFlight.put(label, 0); }
    }

    @Override public synchronized IFoundgine get(String label) {
        FoundgineModelRegistration registration = models.get(label);
        ensureActive(registration.label());
        IFoundgine existing = engines.get(registration.label());
        if (existing != null) return existing;
        IFoundgine created = Objects.requireNonNull(factory.apply(registration), "factory result");
        engines.put(registration.label(), created);
        return created;
    }

    @Override public IFoundgine getDefault() { return get(models.defaultLabel()); }

    @Override public synchronized FoundgineVersionedRuntimeLease acquire(String label) {
        FoundgineModelRegistration registration = models.get(label);
        String key = registration.label();
        ensureActive(key);
        IFoundgine engine = engines.get(key);
        if (engine == null) {
            engine = Objects.requireNonNull(factory.apply(registration), "factory result");
            engines.put(key, engine);
        }
        String leaseId = java.util.UUID.randomUUID().toString();
        long epoch = coordinator == null ? 0L : coordinator.acquireLease(key, leaseId, distributedLeaseDuration);
        inFlight.put(key, Math.addExact(inFlight.get(key), 1));
        return new FoundgineVersionedRuntimeLease(engine, leaseId, () -> { try { if (coordinator != null) coordinator.releaseLease(key, leaseId, epoch); } finally { release(key); } },
                epoch, coordinator == null ? () -> true : () -> coordinator.renewLease(key, leaseId, epoch, distributedLeaseDuration));
    }

    @Override public FoundgineVersionedRuntimeLease acquireDefault() { return acquire(models.defaultLabel()); }

    @Override public synchronized int getInFlightCount(String label) { String key=models.get(label).label(); return coordinator == null ? inFlight.get(key) : coordinator.getSnapshot(key).activeLeaseCount(); }

    private synchronized void release(String key) {
        int count = inFlight.get(key);
        if (count <= 0) throw new IllegalStateException("Version execution lease accounting underflow.");
        inFlight.put(key, count - 1);
    }

    @Override public synchronized FoundgineModelLifecycleState getLifecycleState(String label) {
        String key=models.get(label).label(); return coordinator == null ? states.get(key) : coordinator.getSnapshot(key).state();
    }

    @Override public synchronized void beginRetirement(String label) {
        String key = models.get(label).label();
        FoundgineModelLifecycleState state = states.get(key);
        if (state == FoundgineModelLifecycleState.RETIRED)
            throw new IllegalStateException("Semantic model '" + key + "' is already retired.");
        if (state == FoundgineModelLifecycleState.RETIRING) return;
        long epoch = coordinator == null ? 0L : coordinator.beginRetirement(key);
        retirementEpochs.put(key, epoch);
        states.put(key, FoundgineModelLifecycleState.RETIRING);
    }

    @Override public synchronized void registerRetirementCleanup(java.util.function.Consumer<String> cleanup) {
        retirementCleanups.add(Objects.requireNonNull(cleanup, "cleanup"));
    }

    @Override public synchronized void completeRetirement(String label) {
        String key = models.get(label).label();
        FoundgineModelLifecycleState state = states.get(key);
        if (state == FoundgineModelLifecycleState.ACTIVE)
            throw new IllegalStateException("Semantic model '" + key + "' must enter retirement before it can be retired.");
        if (state == FoundgineModelLifecycleState.RETIRED) return;
        if (inFlight.get(key) != 0)
            throw new IllegalStateException("Semantic model '" + key + "' still has " + inFlight.get(key) + " in-flight execution(s).");
        if (coordinator != null && coordinator.getSnapshot(key).activeLeaseCount() != 0)
            throw new IllegalStateException("Semantic model '" + key + "' still has distributed execution leases.");
        // Dependent catalogs (for example mutation engines) release their version-owned resources first.
        for (var cleanup : retirementCleanups) cleanup.accept(key);
        IFoundgine engine = engines.get(key);
        // Release version-owned resources only after admission is closed and all leases drain.
        // Keep the release in RETIRING if disposal fails so operators can retry safely.
        if (engine instanceof AutoCloseable closeable) {
            try { closeable.close(); }
            catch (Exception failure) {
                throw new IllegalStateException("Failed to dispose runtime resources for semantic model '" + key + "'.", failure);
            }
        }
        engines.remove(key);
        if (coordinator != null) coordinator.completeRetirement(key, retirementEpochs.get(key));
        states.put(key, FoundgineModelLifecycleState.RETIRED);
    }

    private void ensureActive(String label) {
        FoundgineModelLifecycleState state = coordinator == null ? states.get(label) : coordinator.getSnapshot(label).state();
        if (state != FoundgineModelLifecycleState.ACTIVE)
            throw new IllegalStateException("Semantic model '" + label + "' is "
                    + state.name().toLowerCase(java.util.Locale.ROOT)
                    + " and cannot accept new runtime resolutions.");
    }
}
