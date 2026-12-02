package com.foundgine.runtime.execution;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Starts a cache read while the caller is still being authenticated and authorized.
 *
 * <p>The real result keys are only known after authorization. This class therefore remembers, per request document,
 * the keys that an <em>authorized</em> earlier execution produced, and reads those speculatively next time. Nothing
 * read this way may be used until the current caller has been authenticated and authorized and has produced exactly
 * the same keys ({@link ResultCachePrefetch#resolve}); otherwise the speculative rows are discarded and the authorized
 * keys are looked up normally.
 *
 * <p>An unauthenticated caller cannot create hints, and can at most cause one cache read for a document that an
 * authorized caller already used.
 */
public final class ResultCachePrefetcher {
    private final ConcurrentHashMap<String, String[]> hints = new ConcurrentHashMap<>();
    private final ArrayDeque<String> order = new ArrayDeque<>();
    private final Object gate = new Object();
    private final int maxKeys;
    private int keyCount; // guarded by gate

    public ResultCachePrefetcher() { this(8192); }

    /** @param maxKeys total result keys remembered across all documents; the oldest documents are forgotten */
    public ResultCachePrefetcher(int maxKeys) {
        if (maxKeys <= 0) throw new IllegalArgumentException("maxKeys must be positive");
        this.maxKeys = maxKeys;
    }

    /** Returns {@code null} when nothing is known about this document yet. */
    public ResultCachePrefetch tryBegin(IResultCache cache, String documentKey) {
        if (cache == null) throw new IllegalArgumentException("cache is required");
        if (documentKey == null) throw new IllegalArgumentException("documentKey is required");
        String[] keys = hints.get(documentKey);
        return keys != null ? new ResultCachePrefetch(cache, keys) : null;
    }

    /** Call only after the request was authenticated and authorized. */
    public void remember(String documentKey, List<String> authorizedKeys) {
        if (documentKey == null) throw new IllegalArgumentException("documentKey is required");
        if (authorizedKeys == null) throw new IllegalArgumentException("authorizedKeys is required");
        String[] known = hints.get(documentKey);
        if (known != null && ResultCachePrefetch.sameKeys(known, authorizedKeys)) return;

        if (authorizedKeys.isEmpty() || authorizedKeys.size() > maxKeys) return;

        String[] copy = authorizedKeys.toArray(new String[0]);
        synchronized (gate) {
            String[] previous = hints.get(documentKey);
            if (previous != null) keyCount -= previous.length;
            else order.addLast(documentKey);

            hints.put(documentKey, copy);
            keyCount += copy.length;
            while (keyCount > maxKeys && !order.isEmpty()) {
                String[] removed = hints.remove(order.removeFirst());
                if (removed != null) keyCount -= removed.length;
            }
        }
    }
}
