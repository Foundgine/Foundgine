package com.foundgine.runtime.execution;

import com.foundgine.core.execution.ExecutionResult;

import java.time.Duration;
import java.time.Instant;
import com.foundgine.core.semantic.SemanticRequest;

/**
 * Result-cache contract. MemoryResultCache is process-local; provider implementations may share entries
 * across replicas. Cache hits never replace authorization or warrant validation.
 */
public interface IResultCache extends IResultCacheInvalidator {
    long generation();
    CachedResult tryGetResult(String key);
    boolean trySetResult(String key, ExecutionResult result, Duration ttl, long observedGeneration);
    ResultHandle tryGetHandle(String token);
    void setHandle(String token, ResultHandle handle, Duration ttl);
    record CachedResult(ExecutionResult result, Instant cachedAt, Instant expiresAt) { }
    record ResultHandle(SemanticRequest request, String partition, Instant expiresAt) { }
}
