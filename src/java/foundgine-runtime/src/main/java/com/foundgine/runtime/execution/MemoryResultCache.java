package com.foundgine.runtime.execution;

import com.foundgine.core.execution.ExecutionResult;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Thread-safe bounded in-memory cache with TTL and FIFO eviction. */
public final class MemoryResultCache implements IResultCache {
    private final int maxEntries;
    private final LinkedHashMap<String, CachedResult> results = new LinkedHashMap<>();
    private final LinkedHashMap<String, ResultHandle> handles = new LinkedHashMap<>();
    private long generation;
    public MemoryResultCache() { this(1024); }
    public MemoryResultCache(int maxEntries) {
        if (maxEntries <= 0) throw new IllegalArgumentException("maxEntries must be positive");
        this.maxEntries = maxEntries;
    }
    @Override public synchronized long generation() { return generation; }
    @Override public synchronized CachedResult tryGetResult(String key) {
        CachedResult value = results.get(key);
        if (value == null) return null;
        if (!value.expiresAt().isAfter(Instant.now())) { results.remove(key); return null; }
        return value;
    }
    @Override public synchronized boolean trySetResult(String key, ExecutionResult result, Duration ttl, long observedGeneration) {
        if (ttl == null || ttl.isZero() || ttl.isNegative() || observedGeneration != generation) return false;
        if (!results.containsKey(key)) evict(results);
        Instant now = Instant.now();
        results.put(key, new CachedResult(result, now, now.plus(ttl)));
        return true;
    }
    @Override public synchronized ResultHandle tryGetHandle(String token) {
        ResultHandle value = handles.get(token);
        if (value == null) return null;
        if (!value.expiresAt().isAfter(Instant.now())) { handles.remove(token); return null; }
        return value;
    }
    @Override public synchronized void setHandle(String token, ResultHandle handle, Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) return;
        if (!handles.containsKey(token)) evict(handles);
        handles.put(token, new ResultHandle(handle.request(), handle.partition(), Instant.now().plus(ttl)));
    }
    @Override public synchronized void invalidateAll() { generation++; results.clear(); }
    private <T> void evict(LinkedHashMap<String,T> map) {
        while (map.size() >= maxEntries && !map.isEmpty()) map.remove(map.keySet().iterator().next());
    }
}
