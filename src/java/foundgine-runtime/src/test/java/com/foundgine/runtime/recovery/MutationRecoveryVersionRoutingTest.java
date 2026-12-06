package com.foundgine.runtime.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.mutation.IMutationReconciler;
import com.foundgine.core.execution.mutation.MutationReconciliationVerdict;
import com.foundgine.core.semantic.SemanticModelBuilder;
import com.foundgine.runtime.IFoundgineMutations;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.runtime.semantics.FoundgineModelCatalog;
import com.foundgine.runtime.semantics.FoundgineVersionedMutationLease;
import com.foundgine.runtime.semantics.FoundgineVersionedMutationRecoveryRouter;
import com.foundgine.runtime.semantics.IFoundgineVersionedMutationCatalog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A record is reconciled only by the engine of the model version that wrote it. */
class MutationRecoveryVersionRoutingTest {
    private static final Instant T0 = Instant.parse("2026-01-02T03:04:05Z");
    private static final Clock LATER = Clock.fixed(T0.plus(Duration.ofHours(1)), ZoneOffset.UTC);

    private static MutationExecutionRecord started(String key, String version, String fingerprint) {
        var receipt = new ExecutionReceipt("r-" + key, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
                T0, T0, List.of(1), List.of("write"), "pending", null, null, null, null, null, null);
        return new MutationExecutionRecord("t", "s", key, "r-" + key, "plan", "corr-" + key, MutationExecutionState.STARTED,
                1, 0, T0, T0, T0.plusSeconds(60), receipt, List.of(), false, null, version, fingerprint);
    }

    private static MutationRecoveryWorkerOptions opts() {
        return MutationRecoveryWorkerOptions.defaults().withPollInterval(Duration.ofSeconds(10)).withBatchSize(10).withJitterFraction(0);
    }

    @Test
    void eachRecordIsReconciledByTheEngineOfItsOwnVersionAndUnknownVersionsAreLeftAlone() throws Exception {
        var ledger = new InMemoryMutationExecutionLedger();
        ledger.tryCreate(started("a", "v1", "fp1"));
        ledger.tryCreate(started("b", "v2", "fp2"));
        ledger.tryCreate(started("c", "v0-retired", "fp0"));
        var v1Calls = new AtomicInteger();
        var v2Calls = new AtomicInteger();
        IMutationReconciler v1 = q -> { v1Calls.incrementAndGet(); return MutationReconciliationVerdict.notApplied("gone"); };
        IMutationReconciler v2 = q -> { v2Calls.incrementAndGet(); return MutationReconciliationVerdict.notApplied("gone"); };
        var engines = Map.of(
                "v1", new MutationRecovery(ledger, v1, new InMemoryAuditLog(), LATER),
                "v2", new MutationRecovery(ledger, v2, new InMemoryAuditLog(), LATER));
        var closed = new AtomicInteger();
        MutationRecoveryRouter router = new MutationRecoveryRouter() {
            @Override public List<MutationExecutionRecord> listUnresolved(int limit) { return ledger.listUnresolved(limit); }
            @Override public Route route(MutationExecutionRecord record) {
                var engine = engines.get(record.semanticVersion());
                return engine == null ? null : new Route(engine, closed::incrementAndGet);
            }
        };
        var worker = new MutationRecoveryWorker(router, opts(), LATER, () -> 0.5);

        var pass = worker.runOnce();

        assertEquals(3, pass.listed());
        assertEquals(2, pass.aborted());
        assertEquals(1, pass.unroutable());
        assertEquals(1, v1Calls.get());
        assertEquals(1, v2Calls.get());
        assertEquals(2, closed.get(), "routes are released after reconciling");
        assertEquals(1, worker.status().unroutable());
        assertEquals(MutationExecutionState.STARTED, ledger.find("t", "s", "c", "v0-retired", "fp0").orElseThrow().state());
        assertEquals(0, worker.runOnce().attempted(), "the unroutable record is deferred");
    }

    @Test
    void theVersionedRouterNeverRoutesUnknownVersionsChangedFingerprintsOrUnversionedRecords() {
        var models = new FoundgineModelCatalog(Map.of("v1", new SemanticModelBuilder().build()), "v1");
        var router = new FoundgineVersionedMutationRecoveryRouter(new ThrowingCatalog(), models);
        var good = models.get("v1").model().contractFingerprint();

        assertNull(router.route(started("a", null, null)), "unversioned record");
        assertNull(router.route(started("b", "v9", good)), "version not registered");
        assertNull(router.route(started("c", "v1", "not-the-fingerprint")), "contract changed since it was written");
    }

    /** Any use of the catalog fails the test: the router must reject these records before touching an engine. */
    private static final class ThrowingCatalog implements IFoundgineVersionedMutationCatalog {
        @Override public IFoundgineMutations get(String label) { throw new AssertionError("catalog consulted"); }
        @Override public IFoundgineMutations getDefault() { throw new AssertionError("catalog consulted"); }
        @Override public FoundgineVersionedMutationLease acquire(String label) { throw new AssertionError("catalog consulted"); }
        @Override public FoundgineVersionedMutationLease acquireDefault() { throw new AssertionError("catalog consulted"); }
    }
}
