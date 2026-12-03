package com.foundgine.runtime.execution;

import java.time.Instant;
import java.util.UUID;

/**
 * "Every cached result for {@code namespace} is now suspect." Carries no rows, keys or identity, so it is safe to put
 * on any broker. {@code eventId} is the idempotency key.
 *
 * @param eventId unique per invalidation; consumers de-duplicate by it
 * @param namespace matches {@code FoundgineOptions.resultCacheNamespace}; replicas ignore other namespaces
 * @param originReplicaId the replica that observed the write
 * @param originApplied true when the origin already invalidated its own cache; false when that failed, so the origin
 *        must apply the event like any other replica
 * @param occurredAt wall clock of the origin; informational only, never used for ordering
 */
public record ResultCacheInvalidation(UUID eventId, String namespace, String originReplicaId, boolean originApplied,
        Instant occurredAt) {
    public ResultCacheInvalidation {
        if (eventId == null) throw new IllegalArgumentException("eventId is required");
        if (namespace == null || namespace.isBlank()) throw new IllegalArgumentException("namespace is required");
        if (originReplicaId == null || originReplicaId.isBlank()) throw new IllegalArgumentException("originReplicaId is required");
        if (occurredAt == null) throw new IllegalArgumentException("occurredAt is required");
    }
}
