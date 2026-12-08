package com.foundgine.runtime.execution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded, expiring, single-use storage for opaque mutation approval handles.
 *
 * <p>The supplied handle should be a cryptographically random identifier created by the approval
 * issuer. Only its SHA-256 digest is retained. A handle is bound to the tenant and role that
 * received it and is consumed atomically when taken by that same caller context.
 *
 * @param <T> trusted approval data retained behind the opaque handle
 */
public final class MutationApprovalHandleStore<T> {
    private record Entry<T>(T value, String tenantId, String role, Instant expiresAt) {}

    private final Map<String, Entry<T>> entries = new HashMap<>();
    private final Duration lifetime;
    private final int capacity;
    private final Clock clock;

    public MutationApprovalHandleStore() {
        this(Duration.ofMinutes(10), 512, Clock.systemUTC());
    }

    public MutationApprovalHandleStore(Duration lifetime, int capacity, Clock clock) {
        this.lifetime = Objects.requireNonNull(lifetime, "lifetime");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (lifetime.isZero() || lifetime.isNegative()) {
            throw new IllegalArgumentException("lifetime must be positive");
        }
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    /** Stores trusted approval data behind the supplied opaque handle. */
    public synchronized Instant put(String handle, T value, String tenantId, String role) {
        if (handle == null || handle.isBlank() || handle.length() > 256)
            throw new IllegalArgumentException("Approval handle is invalid.");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(role, "role");
        pruneExpired();
        if (entries.size() >= capacity) throw new StoreFullException("The approval store is full.");
        String digest = digest(handle);
        if (entries.containsKey(digest)) throw new IllegalStateException("Approval handle already exists.");
        Instant expiresAt = clock.instant().plus(lifetime);
        entries.put(digest, new Entry<>(value, tenantId, role, expiresAt));
        return expiresAt;
    }

    /** Validates caller binding and atomically consumes the handle. */
    public synchronized T take(String handle, String tenantId, String role) {
        if (handle == null || handle.isBlank() || handle.length() > 256)
            throw new InvalidApprovalHandleException("Approval handle is invalid.");
        String digest = digest(handle);
        Entry<T> entry = entries.get(digest);
        if (entry == null || !entry.expiresAt().isAfter(clock.instant())) {
            entries.remove(digest);
            throw new InvalidApprovalHandleException("The approval is missing, expired or already used.");
        }
        if (!fixedEquals(entry.tenantId(), tenantId) || !fixedEquals(entry.role(), role))
            throw new ApprovalCallerMismatchException("The approval belongs to a different caller context.");
        entries.remove(digest);
        return entry.value();
    }

    public synchronized int size() {
        pruneExpired();
        return entries.size();
    }

    private void pruneExpired() {
        Instant now = clock.instant();
        entries.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean fixedEquals(String left, String right) {
        if (right == null) return false;
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    public static final class InvalidApprovalHandleException extends RuntimeException {
        public InvalidApprovalHandleException(String message) { super(message); }
    }

    public static final class ApprovalCallerMismatchException extends RuntimeException {
        public ApprovalCallerMismatchException(String message) { super(message); }
    }

    public static final class StoreFullException extends RuntimeException {
        public StoreFullException(String message) { super(message); }
    }
}
