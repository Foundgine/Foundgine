package com.foundgine.core.execution;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * <p>Runtime values supplied to an already-planned execution. Semantic planning remains independent
 * of these values. A deadline is an execution-time security boundary and is never part of semantic
 * plan shape.
 */
public record ExecutionContext(Map<String, Object> values, Instant deadlineUtc) {

    /** Reserved engine-owned execution values used by transactional mutation fencing. */
    public static final String VERSION_FENCE_VERSION = "foundgine.version.fence.version";
    public static final String VERSION_FENCE_EPOCH = "foundgine.version.fence.epoch";
    /** Opaque distributed lease identity used to reject expired or released mutation leases. */
    public static final String VERSION_FENCE_LEASE_ID = "foundgine.version.fence.lease-id";

    public Optional<String> versionFenceVersion() {
        Object value = effectiveValues().get(VERSION_FENCE_VERSION);
        return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
    }

    public Optional<Long> versionFenceEpoch() {
        Object value = effectiveValues().get(VERSION_FENCE_EPOCH);
        if (value instanceof Long number) return Optional.of(number);
        if (value instanceof Integer number) return Optional.of(number.longValue());
        return Optional.empty();
    }

    public Optional<String> versionFenceLeaseId() {
        Object value = effectiveValues().get(VERSION_FENCE_LEASE_ID);
        return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
    }

    public boolean hasVersionFence() {
        return effectiveValues().containsKey(VERSION_FENCE_VERSION)
                || effectiveValues().containsKey(VERSION_FENCE_EPOCH)
                || effectiveValues().containsKey(VERSION_FENCE_LEASE_ID);
    }


    public static final ExecutionContext EMPTY = new ExecutionContext(Map.of(), null);

    public ExecutionContext(Map<String, Object> values) {
        this(values, null);
    }

    public Map<String, Object> effectiveValues() {
        return values != null ? values : Map.of();
    }

    public Optional<Object> tryGetValue(String path) {
        return Optional.ofNullable(effectiveValues().get(path));
    }

    public void ensureWithinDeadline() {
        ensureWithinDeadline(Instant.now());
    }

    public void ensureWithinDeadline(Instant now) {
        Instant effectiveNow = now != null ? now : Instant.now();
        if (deadlineUtc != null && !effectiveNow.isBefore(deadlineUtc)) {
            throw new IllegalStateException(
                    "Execution deadline '" + deadlineUtc + "' has expired.");
        }
    }

    public ExecutionContext withDeadline(Instant deadline) {
        return new ExecutionContext(values, deadline);
    }

    /**
     * Returns a copy with {@code additional} merged over the existing values (additional wins) and the same deadline.
     * Used by the runtime to add engine-owned keys without mutating the caller's context.
     */
    public ExecutionContext withValues(Map<String, Object> additional) {
        var merged = new java.util.LinkedHashMap<String, Object>(effectiveValues());
        if (additional != null) merged.putAll(additional);
        return new ExecutionContext(java.util.Collections.unmodifiableMap(merged), deadlineUtc);
    }

    public CancellationTokenSource createDeadlineCancellationSource(CancellationToken callerToken) {
        ensureWithinDeadline();
        CancellationTokenSource source =
                CancellationTokenSource.createLinkedTokenSource(callerToken);
        if (deadlineUtc != null) {
            Duration remaining = Duration.between(Instant.now(), deadlineUtc);
            if (remaining.isZero() || remaining.isNegative()) {
                source.cancel();
            } else {
                source.cancelAfter(remaining);
            }
        }
        return source;
    }
}
