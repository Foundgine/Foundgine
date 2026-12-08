package com.foundgine.providers.tools.mcp.redis;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A {@link RedisScriptBackend} that can also run a script without blocking the calling thread (the C#
 * {@code IAsyncRedisScriptBackend}). The returned future completes exceptionally for an unreachable server or an
 * error reply.
 */
public interface AsyncRedisScriptBackend extends RedisScriptBackend {
    CompletableFuture<List<String>> evalAsync(String script, List<String> keys, List<String> args);
}
