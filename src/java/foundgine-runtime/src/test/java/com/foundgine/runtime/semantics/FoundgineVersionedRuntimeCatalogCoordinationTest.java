package com.foundgine.runtime.semantics;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.IFoundgine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Catalog behaviour against a lifecycle coordinator: no remote call under the catalog lock, best-effort release, and
 *  consistent retirement across replicas that share one coordinator. */
class FoundgineVersionedRuntimeCatalogCoordinationTest {
    private static final Duration LEASE = Duration.ofMinutes(2);

    private static FoundgineModelCatalog models(String... labels) {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        Map<String, SemanticModel> map = new java.util.LinkedHashMap<>();
        for (String label : labels) map.put(label, model);
        return new FoundgineModelCatalog(map, labels[0]);
    }

    private static java.util.function.Function<FoundgineModelRegistration, IFoundgine> engines(AtomicInteger closeCount) {
        return registration -> (IFoundgine) java.lang.reflect.Proxy.newProxyInstance(
                IFoundgine.class.getClassLoader(), new Class<?>[] { IFoundgine.class, AutoCloseable.class },
                (proxy, method, args) -> {
                    if (method.getName().equals("close")) { closeCount.incrementAndGet(); return null; }
                    throw new UnsupportedOperationException("Lifecycle-only test proxy");
                });
    }

    /** Delegates to a real coordinator but lets a test block or fail individual operations. */
    private static final class ControlledCoordinator implements IFoundgineVersionLifecycleCoordinator {
        final IFoundgineVersionLifecycleCoordinator inner;
        volatile CountDownLatch acquireGate;
        final CountDownLatch acquireEntered = new CountDownLatch(1);
        volatile boolean failAcquire;
        volatile boolean failRelease;
        ControlledCoordinator(IFoundgineVersionLifecycleCoordinator inner) { this.inner = inner; }
        @Override public FoundgineVersionLifecycleSnapshot getSnapshot(String version) { return inner.getSnapshot(version); }
        @Override public long acquireLease(String version, String leaseId, Duration duration) {
            acquireEntered.countDown();
            CountDownLatch gate = acquireGate;
            if (gate != null) {
                try { gate.await(30, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (failAcquire) throw new IllegalStateException("coordinator unavailable");
            return inner.acquireLease(version, leaseId, duration);
        }
        @Override public boolean renewLease(String version, String leaseId, long epoch, Duration duration) { return inner.renewLease(version, leaseId, epoch, duration); }
        @Override public void releaseLease(String version, String leaseId, long epoch) {
            if (failRelease) throw new IllegalStateException("coordinator unavailable");
            inner.releaseLease(version, leaseId, epoch);
        }
        @Override public long beginRetirement(String version) { return inner.beginRetirement(version); }
        @Override public void completeRetirement(String version, long epoch) { inner.completeRetirement(version, epoch); }
    }

    @Test void aSlowCoordinatorCallDoesNotBlockOtherResolutions() throws Exception {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1", "v2")));
        var gate = new CountDownLatch(1);
        coordinator.acquireGate = gate;
        var runtimes = new FoundgineVersionedRuntimeCatalog(models("v1", "v2"), engines(new AtomicInteger()), coordinator, LEASE);

        CompletableFuture<FoundgineVersionedRuntimeLease> slow = CompletableFuture.supplyAsync(() -> runtimes.acquire("v1"));
        assertTrue(coordinator.acquireEntered.await(10, TimeUnit.SECONDS));

        // v1's lease acquisition is stuck inside the coordinator. Other work must still complete.
        assertNotNull(CompletableFuture.supplyAsync(() -> runtimes.get("v2")).get(10, TimeUnit.SECONDS),
                "get(v2) was blocked behind a coordinator call made under the lock");
        assertEquals(FoundgineModelLifecycleState.ACTIVE,
                CompletableFuture.supplyAsync(() -> runtimes.getLifecycleState("v1")).get(10, TimeUnit.SECONDS));

        gate.countDown();
        slow.get(10, TimeUnit.SECONDS).close();
    }

    @Test void aPendingLeaseAcquisitionKeepsRetirementFromClosingTheEngine() throws Exception {
        var closeCount = new AtomicInteger();
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1")));
        var gate = new CountDownLatch(1);
        coordinator.acquireGate = gate;
        var runtimes = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(closeCount), coordinator, LEASE);

        CompletableFuture<FoundgineVersionedRuntimeLease> pending = CompletableFuture.supplyAsync(() -> runtimes.acquire("v1"));
        assertTrue(coordinator.acquireEntered.await(10, TimeUnit.SECONDS));
        runtimes.beginRetirement("v1");
        assertThrows(IllegalStateException.class, () -> runtimes.completeRetirement("v1"));
        assertEquals(0, closeCount.get());

        gate.countDown();
        // The coordinator closed admission before the lease was granted, so the acquisition fails and frees its slot.
        var failure = assertThrows(ExecutionException.class, () -> pending.get(10, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        runtimes.completeRetirement("v1");
        assertEquals(1, closeCount.get());
    }

    @Test void aFailedLeaseAcquisitionDoesNotLeakALocalSlot() {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1")));
        coordinator.failAcquire = true;
        var runtimes = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), coordinator, LEASE);

        assertThrows(IllegalStateException.class, () -> runtimes.acquire("v1"));
        runtimes.beginRetirement("v1");
        runtimes.completeRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRED, runtimes.getLifecycleState("v1"));
    }

    @Test void closingALeaseSurvivesAFailedReleaseAndReportsIt() {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1")));
        List<String> reported = new ArrayList<>();
        var runtimes = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), coordinator, LEASE,
                (label, failure) -> reported.add(label));

        var lease = runtimes.acquire("v1");
        coordinator.failRelease = true;
        lease.close(); // must not throw

        assertEquals(List.of("v1"), reported);
        // The lease is still held by the coordinator until it expires, so retirement correctly waits.
        runtimes.beginRetirement("v1");
        assertThrows(IllegalStateException.class, () -> runtimes.completeRetirement("v1"));
        lease.close(); // second close is a harmless no-op
    }

    @Test void aReplicaThatDidNotStartRetirementCanCompleteIt() {
        var closeCount = new AtomicInteger();
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var a = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(closeCount), shared, LEASE);
        var b = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(closeCount), shared, LEASE);
        a.acquire("v1").close();
        b.acquire("v1").close();

        a.beginRetirement("v1");
        // B never called beginRetirement: completing must not fail on missing local bookkeeping.
        assertThrows(IllegalStateException.class, () -> b.get("v1"));
        b.completeRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRED, b.getLifecycleState("v1"));
        assertEquals(1, closeCount.get());

        // A converges: the cluster is already retired, A releases its own engine and does not fail.
        a.completeRetirement("v1");
        assertEquals(2, closeCount.get());
        assertEquals(FoundgineModelLifecycleState.RETIRED, a.getLifecycleState("v1"));
    }

    @Test void beginningRetirementOfAVersionTheClusterAlreadyRetiredIsRejectedOnEveryReplica() {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var a = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE);
        var b = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE);
        a.beginRetirement("v1");
        a.completeRetirement("v1");

        assertThrows(IllegalStateException.class, () -> b.beginRetirement("v1"));
        assertEquals(FoundgineModelLifecycleState.RETIRED, b.getLifecycleState("v1"));
    }

    @Test void aReplicaWithAnInFlightExecutionBlocksClusterRetirementCompletion() {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var a = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE);
        var b = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE);

        var held = b.acquire("v1");
        a.beginRetirement("v1");
        assertThrows(IllegalStateException.class, () -> a.completeRetirement("v1")); // B's lease is still live
        held.close();
        a.completeRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRED, a.getLifecycleState("v1"));
    }

    @Test void theHeartbeatKeepsALeaseAliveBeyondItsDistributedDuration() throws Exception {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var catalog = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, Duration.ofMillis(300));
        try (var lease = catalog.acquire("v1")) {
            Thread.sleep(900); // three lease durations with no manual renew
            assertTrue(lease.isHeld());
            assertEquals(1, shared.getSnapshot("v1").activeLeaseCount());
        }
        assertEquals(0, shared.getSnapshot("v1").activeLeaseCount());
    }

    @Test void withTheHeartbeatDisabledTheLeaseExpiresUnlessRenewedManually() throws Exception {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var catalog = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, Duration.ofMillis(150), null, Duration.ZERO);
        try (var lease = catalog.acquire("v1")) {
            Thread.sleep(400);
            assertEquals(0, shared.getSnapshot("v1").activeLeaseCount());
            assertFalse(lease.renew());
        }
    }

    @Test void aLeaseTheClusterRetiredAndForgotIsReportedLostThroughTheSignal() throws Exception {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        var catalog = new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, Duration.ofSeconds(1), null, Duration.ofMillis(50));
        var lease = catalog.acquire("v1");
        long epoch = shared.beginRetirement("v1");
        shared.releaseLease("v1", lease.leaseId(), lease.fencingEpoch()); // simulates the coordinator dropping the lease
        shared.completeRetirement("v1", epoch);
        lease.lostSignal().get(5, TimeUnit.SECONDS);
        assertFalse(lease.isHeld());
        assertThrows(IllegalStateException.class, lease::throwIfLost);
        lease.close();
    }

    @Test void rejectsAHeartbeatIntervalThatIsNotShorterThanTheLeaseDuration() {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(List.of("v1"));
        assertThrows(IllegalArgumentException.class, () -> new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE, null, LEASE));
        assertThrows(IllegalArgumentException.class, () -> new FoundgineVersionedRuntimeCatalog(models("v1"), engines(new AtomicInteger()), shared, LEASE, null, Duration.ofSeconds(-1)));
    }
}
