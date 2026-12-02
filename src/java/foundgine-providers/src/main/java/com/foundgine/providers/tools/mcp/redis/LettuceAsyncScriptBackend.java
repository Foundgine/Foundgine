package com.foundgine.providers.tools.mcp.redis;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.async.RedisAsyncCommands;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * {@link AsyncRedisScriptBackend} over Lettuce's asynchronous API. Blocking {@link #eval} is also supported (it waits
 * for the same call), so one instance can serve both the synchronous and the batched paths of
 * {@code RedisResultCache}. Scripts run by {@code EVALSHA} with an {@code EVAL} fallback on {@code NOSCRIPT}, as in
 * {@link LettuceScriptBackend}. Lettuce is an optional dependency; configure a command timeout on the client.
 */
public final class LettuceAsyncScriptBackend implements AsyncRedisScriptBackend {
    private final RedisAsyncCommands<String, String> commands;

    public LettuceAsyncScriptBackend(RedisAsyncCommands<String, String> commands) {
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    @Override
    public CompletableFuture<List<String>> evalAsync(String script, List<String> keys, List<String> args) {
        String[] k = keys.toArray(new String[0]);
        String[] a = args.toArray(new String[0]);
        CompletableFuture<List<Object>> first;
        try {
            first = commands.<List<Object>>evalsha(LettuceScriptBackend.sha1(script), ScriptOutputType.MULTI, k, a)
                    .toCompletableFuture();
        } catch (RuntimeException e) { return CompletableFuture.failedFuture(e); }
        return first.handle((reply, failure) -> {
            if (failure == null) return CompletableFuture.completedFuture(reply);
            Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            if (!LettuceScriptBackend.isNoScript(cause)) return CompletableFuture.<List<Object>>failedFuture(cause);
            return commands.<List<Object>>eval(script, ScriptOutputType.MULTI, k, a).toCompletableFuture();
        }).thenCompose(f -> f).thenApply(LettuceScriptBackend::toStrings);
    }

    @Override
    public List<String> eval(String script, List<String> keys, List<String> args) {
        try {
            return evalAsync(script, keys, args).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw e;
        }
    }
}
