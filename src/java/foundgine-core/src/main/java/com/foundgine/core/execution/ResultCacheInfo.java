package com.foundgine.core.execution;

import java.time.Instant;

/** Client-visible metadata for an authorized, cacheable read. The handle is opaque and is not a credential. */
public record ResultCacheInfo(String handle, boolean fromCache, Instant cachedAt, Instant handleExpiresAt) { }
