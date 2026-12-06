package com.foundgine.runtime.semantics;

import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationRecovery;
import com.foundgine.runtime.recovery.MutationRecoveryRouter;
import com.foundgine.runtime.recovery.MutationRecoveryWorker;
import com.foundgine.runtime.recovery.MutationRecoveryWorkerOptions;
import java.time.Clock;
import java.util.concurrent.ThreadLocalRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Routes each unresolved execution to the mutation engine of the model version that recorded it. A record is routed
 * only when its semantic version names a registered, ACTIVE version whose current contract fingerprint equals the
 * recorded one, and the version's engine has an execution ledger. The version lease is held while the record is
 * reconciled, so retirement cannot dispose the engine mid-reconciliation. Anything else is left unresolved for the
 * worker to report (never reconciled by another version's provider). All version engines share the ledger configured
 * on the host, so listing goes through whichever active version has one.
 */
public final class FoundgineVersionedMutationRecoveryRouter implements MutationRecoveryRouter {
    private final IFoundgineVersionedMutationCatalog catalog;
    private final IFoundgineModelCatalog models;

    public FoundgineVersionedMutationRecoveryRouter(IFoundgineVersionedMutationCatalog catalog, IFoundgineModelCatalog models) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.models = Objects.requireNonNull(models, "models");
    }

    /** A worker that recovers every active version through this router. Call {@code start()} on it. */
    public MutationRecoveryWorker worker(MutationRecoveryWorkerOptions options) {
        return new MutationRecoveryWorker(this, options, Clock.systemUTC(), () -> ThreadLocalRandom.current().nextDouble());
    }

    @Override public List<MutationExecutionRecord> listUnresolved(int limit) {
        List<String> labels = new ArrayList<>(models.labels());
        labels.sort(Comparator.comparing((String l) -> l.equalsIgnoreCase(models.defaultLabel()) ? 0 : 1).thenComparing(Comparator.naturalOrder()));
        for (String label : labels) {
            try {
                if (models.get(label).mutationProvider() == null) continue;
                var recovery = catalog.get(label).recovery();
                if (recovery.isPresent()) return recovery.get().listUnresolved(limit);
            } catch (IllegalStateException | IllegalArgumentException | NoSuchElementException unavailable) {
                // retired, draining or unconfigured: try the next version
            }
        }
        throw new IllegalStateException("No active model version has a mutation execution ledger, so unresolved executions cannot be listed.");
    }

    @Override public Route route(MutationExecutionRecord record) {
        Objects.requireNonNull(record, "record");
        String version = record.semanticVersion();
        String fingerprint = record.contractFingerprint();
        if (version == null || version.isEmpty() || fingerprint == null || fingerprint.isEmpty()) return null;
        FoundgineModelRegistration registration;
        try { registration = models.get(version); }
        catch (IllegalStateException | IllegalArgumentException | NoSuchElementException unknown) { return null; }
        if (!fingerprint.equals(registration.model().contractFingerprint())) return null;

        FoundgineVersionedMutationLease lease;
        try { lease = catalog.acquire(registration.label()); }
        catch (IllegalStateException | IllegalArgumentException | NoSuchElementException unavailable) { return null; } // retired, draining or unconfigured
        var recovery = lease.engine().recovery();
        if (recovery.isEmpty()) { lease.close(); return null; }
        return new Route(recovery.get(), lease);
    }
}
