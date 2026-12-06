package com.foundgine.core.execution;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExecutionContextVersionFenceTest {
    @Test void withValuesPreservesDeadlineAndCarriesVersionFence() {
        var deadline = Instant.parse("2026-12-07T00:00:00Z");
        var original = new ExecutionContext(Map.of("request", "r1"), deadline);
        var fenced = original.withValues(Map.of(
                ExecutionContext.VERSION_FENCE_VERSION, "v2",
                ExecutionContext.VERSION_FENCE_EPOCH, 17L,
                ExecutionContext.VERSION_FENCE_LEASE_ID, "lease-1"));

        assertEquals(deadline, fenced.deadlineUtc());
        assertEquals("r1", fenced.effectiveValues().get("request"));
        assertEquals("v2", fenced.versionFenceVersion().orElseThrow());
        assertEquals(17L, fenced.versionFenceEpoch().orElseThrow());
        assertEquals("lease-1", fenced.versionFenceLeaseId().orElseThrow());
        assertTrue(fenced.hasVersionFence());
        assertFalse(original.hasVersionFence());
    }

    @Test void partialFenceIsDetectableAndMustBeRejectedByProvider() {
        var partial = new ExecutionContext(Map.of(ExecutionContext.VERSION_FENCE_VERSION, "v2"));
        assertTrue(partial.hasVersionFence());
        assertTrue(partial.versionFenceEpoch().isEmpty());
        assertTrue(partial.versionFenceLeaseId().isEmpty());
    }
}
