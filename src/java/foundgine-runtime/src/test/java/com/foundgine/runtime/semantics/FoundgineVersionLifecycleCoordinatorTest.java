package com.foundgine.runtime.semantics;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class FoundgineVersionLifecycleCoordinatorTest {
    @Test void retirementClosesAdmissionButAllowsExistingLeaseRenewalAndWaitsForRelease() {
        var coordinator = new InMemoryFoundgineVersionLifecycleCoordinator(java.util.List.of("v1"));
        long leaseEpoch = coordinator.acquireLease("v1", "lease-a", Duration.ofMinutes(1));
        long retirementEpoch = coordinator.beginRetirement("v1");
        assertTrue(retirementEpoch > leaseEpoch);
        assertTrue(coordinator.renewLease("v1", "lease-a", leaseEpoch, Duration.ofMinutes(1)));
        assertThrows(IllegalStateException.class, () -> coordinator.acquireLease("v1", "lease-b", Duration.ofMinutes(1)));
        assertThrows(IllegalStateException.class, () -> coordinator.completeRetirement("v1", retirementEpoch));
        coordinator.releaseLease("v1", "lease-a", leaseEpoch);
        coordinator.completeRetirement("v1", retirementEpoch);
        assertEquals(FoundgineModelLifecycleState.RETIRED, coordinator.getSnapshot("v1").state());
    }
}
