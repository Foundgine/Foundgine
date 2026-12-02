package com.foundgine.providers.cache.redis;

import com.foundgine.runtime.execution.IResultCache.CachedResult;
import com.foundgine.runtime.execution.IResultCache.ResultHandle;

/**
 * Application-configured serialization boundary for distributed result-cache payloads.
 * Configure the codec for the application's ExecutionResult and SemanticRequest type graph.
 */
public interface RedisResultCacheCodec {
    String serializeResult(CachedResult result);
    CachedResult deserializeResult(String payload);
    String serializeHandle(ResultHandle handle);
    ResultHandle deserializeHandle(String payload);
}
