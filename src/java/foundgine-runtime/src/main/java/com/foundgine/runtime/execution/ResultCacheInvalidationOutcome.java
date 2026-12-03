package com.foundgine.runtime.execution;

/** What {@link PropagatingResultCache#applyRemote} did with an invalidation event. */
public enum ResultCacheInvalidationOutcome {
    /** The inner cache was invalidated. */
    APPLIED,
    /** The event belongs to a different cache namespace. */
    IGNORED_NAMESPACE,
    /** This replica already invalidated for its own write. */
    IGNORED_OWN_ORIGIN,
    /** The event id was already applied (broker redelivery or outbox retry). */
    DUPLICATE
}
