package com.foundgine.runtime.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class MutationApprovalHandleStoreTest {
    @Test
    void handleIsBoundToCallerAndConsumedExactlyOnce() {
        var store = new MutationApprovalHandleStore<String>();
        store.put("opaque-handle", "trusted-payload", "tenant-a", "manager");

        assertThrows(MutationApprovalHandleStore.ApprovalCallerMismatchException.class,
                () -> store.take("opaque-handle", "tenant-b", "manager"));
        assertEquals("trusted-payload", store.take("opaque-handle", "tenant-a", "manager"));
        assertThrows(MutationApprovalHandleStore.InvalidApprovalHandleException.class,
                () -> store.take("opaque-handle", "tenant-a", "manager"));
    }

    @Test
    void expiredHandlesAreRejectedAndPruned() {
        var now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var store = new MutationApprovalHandleStore<String>(Duration.ofMinutes(1), 2, clock);
        store.put("opaque-handle", "payload", "tenant-a", "manager");
        now.set(now.get().plus(Duration.ofMinutes(1)));

        assertThrows(MutationApprovalHandleStore.InvalidApprovalHandleException.class,
                () -> store.take("opaque-handle", "tenant-a", "manager"));
        assertEquals(0, store.size());
    }

    @Test
    void capacityIsBoundedAfterExpiredEntriesArePruned() {
        var store = new MutationApprovalHandleStore<String>(Duration.ofMinutes(1), 1, Clock.systemUTC());
        store.put("first", "one", "tenant-a", "manager");
        assertThrows(MutationApprovalHandleStore.StoreFullException.class,
                () -> store.put("second", "two", "tenant-a", "manager"));
    }
}
