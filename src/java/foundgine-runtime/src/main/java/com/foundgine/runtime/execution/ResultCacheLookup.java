package com.foundgine.runtime.execution;

import com.foundgine.runtime.execution.IResultCache.CachedResult;

import java.util.Collections;
import java.util.List;

/**
 * Answer to a batched lookup. {@code results} has one slot per requested key ({@code null} = miss).
 * {@code generation} was observed no later than the lookup, so it is safe to pass to a later store.
 */
public record ResultCacheLookup(long generation, List<CachedResult> results) {
    public ResultCacheLookup {
        if (results == null) throw new IllegalArgumentException("results is required");
        results = Collections.unmodifiableList(results); // slots may be null, so List.copyOf is not usable
    }
}
