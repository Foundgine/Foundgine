package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;
import com.foundgine.runtime.IFoundgineMutations;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Creates one mutation engine per model version, without host-default mutation fallback. */
public final class FoundgineVersionedMutationCatalog implements IFoundgineVersionedMutationCatalog {
    private final IFoundgineModelCatalog models;
    private final IFoundgineVersionedRuntimeCatalog runtime;
    private final Function<FoundgineModelRegistration, IFoundgineMutations> factory;
    private final Map<String, IFoundgineMutations> engines = new HashMap<>();

    public FoundgineVersionedMutationCatalog(IFoundgineModelCatalog models, IFoundgineVersionedRuntimeCatalog runtime,
            Function<FoundgineModelRegistration, IFoundgineMutations> factory) {
        this.models = Objects.requireNonNull(models, "models");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.runtime.registerRetirementCleanup(this::retireVersion);
    }

    private synchronized void retireVersion(String label) {
        IFoundgineMutations engine = engines.get(label);
        if (engine instanceof AutoCloseable closeable) {
            try { closeable.close(); }
            catch (Exception failure) {
                throw new IllegalStateException("Failed to dispose mutation resources for semantic model '" + label + "'.", failure);
            }
        }
        engines.remove(label);
    }

    @Override public IFoundgineMutations get(String label) {
        FoundgineModelRegistration registration = models.get(label);
        // Hold admission while resolving/creating the engine so retirement cleanup cannot race cache population.
        try (FoundgineVersionedRuntimeLease admission = runtime.acquire(registration.label())) {
            synchronized (this) {
            IFoundgineMutations existing = engines.get(registration.label());
            if (existing != null) return existing;
            if (registration.mutationSchema() == null || registration.mutationProvider() == null)
                throw new IllegalStateException("Semantic model '" + registration.label() + "' has no version-scoped mutation schema and provider.");
            if (registration.authorizationPolicy() == null)
                throw new IllegalStateException("Semantic model '" + registration.label() + "' has no version-scoped authorization policy for mutations.");
            IFoundgineMutations created = Objects.requireNonNull(factory.apply(registration), "mutation factory result");
            engines.put(registration.label(), created);
            return created;
            }
        }
    }

    @Override public IFoundgineMutations getDefault() { return get(models.defaultLabel()); }

    @Override public FoundgineVersionedMutationLease acquire(String label) {
        FoundgineModelRegistration registration = models.get(label);
        FoundgineVersionedRuntimeLease runtimeLease = runtime.acquire(registration.label());
        try {
            synchronized (this) {
                if (registration.mutationSchema() == null || registration.mutationProvider() == null)
                    throw new IllegalStateException("Semantic model '" + registration.label() + "' has no version-scoped mutation schema and provider.");
                if (registration.authorizationPolicy() == null)
                    throw new IllegalStateException("Semantic model '" + registration.label() + "' has no version-scoped authorization policy for mutations.");
                IFoundgineMutations engine = engines.get(registration.label());
                if (engine == null) {
                    engine = Objects.requireNonNull(factory.apply(registration), "mutation factory result");
                    engines.put(registration.label(), engine);
                }
                return new FoundgineVersionedMutationLease(engine, runtimeLease, registration.label());
            }
        } catch (RuntimeException | Error failure) {
            runtimeLease.close();
            throw failure;
        }
    }

    @Override public FoundgineVersionedMutationLease acquireDefault() { return acquire(models.defaultLabel()); }
}
