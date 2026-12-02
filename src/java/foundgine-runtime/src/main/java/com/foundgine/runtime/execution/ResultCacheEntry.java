package com.foundgine.runtime.execution;

import com.foundgine.core.execution.ExecutionResult;

/** One row set to store through {@link IAsyncResultCache#storeAsync}. */
public record ResultCacheEntry(String key, ExecutionResult result) {
    public ResultCacheEntry {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("key must not be blank.");
        if (result == null) throw new IllegalArgumentException("result is required");
    }
}
