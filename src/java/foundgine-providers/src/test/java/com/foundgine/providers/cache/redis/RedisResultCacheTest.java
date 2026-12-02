package com.foundgine.providers.cache.redis;

import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.providers.tools.mcp.redis.AsyncRedisScriptBackend;
import com.foundgine.providers.tools.mcp.redis.RedisScriptBackend;
import com.foundgine.runtime.execution.ResultCacheEntry;
import com.foundgine.runtime.execution.IResultCache.CachedResult;
import com.foundgine.runtime.execution.IResultCache.ResultHandle;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies cross-instance sharing and generation fencing against a deterministic Redis-script test double. */
class RedisResultCacheTest {
    @Test
    void independentInstancesShareResultsAndInvalidation() {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());

        long generation = first.generation();
        var result = new ExecutionResult(List.of());
        assertTrue(first.trySetResult("same-query", result, Duration.ofSeconds(30), generation));
        assertNotNull(second.tryGetResult("same-query"));

        second.invalidateAll();
        assertNull(first.tryGetResult("same-query"));
        assertFalse(first.trySetResult("stale-query", result, Duration.ofSeconds(30), generation));
    }

    @Test
    void independentInstancesShareHandles() {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var handle = new ResultHandle(null, "tenant-a", Instant.now().plusSeconds(60));

        first.setHandle("opaque-token", handle, Duration.ofSeconds(60));
        assertEquals("tenant-a", second.tryGetHandle("opaque-token").partition());
    }

    @Test
    void batchedStoreAndLookupSpanChunksAndAreSharedAcrossInstances() {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var entries = new ArrayList<ResultCacheEntry>();
        var keys = new ArrayList<String>();
        for (int i = 0; i < 250; i++) {
            entries.add(new ResultCacheEntry("q" + i, new ExecutionResult(List.of())));
            keys.add("q" + i);
        }
        keys.add("absent");

        int stored = first.storeAsync(entries, Duration.ofSeconds(30), first.generation()).join();
        var lookup = second.lookupAsync(keys).join();

        assertEquals(250, stored);
        assertEquals(3, redis.setManyCalls); // 100 + 100 + 50
        assertEquals(3, redis.getManyCalls); // 100 + 100 + 51
        assertEquals(251, lookup.results().size());
        for (int i = 0; i < 250; i++) assertNotNull(lookup.results().get(i));
        assertNull(lookup.results().get(250));
        assertEquals(first.generation(), lookup.generation());
    }

    @Test
    void aBatchStoredUnderAnObsoleteGenerationIsRejectedAndInvalidationHidesBatchedRows() {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var rows = List.of(new ResultCacheEntry("a", new ExecutionResult(List.of())), new ResultCacheEntry("b", new ExecutionResult(List.of())));
        long observed = first.lookupAsync(List.of("a", "b")).join().generation();

        assertEquals(2, first.storeAsync(rows, Duration.ofSeconds(30), observed).join().intValue());
        second.invalidateAll();

        assertEquals(0, first.storeAsync(rows, Duration.ofSeconds(30), observed).join().intValue());
        var after = first.lookupAsync(List.of("a", "b")).join();
        assertNull(after.results().get(0));
        assertNull(after.results().get(1));
        assertTrue(after.generation() > observed);
    }

    @Test
    void emptyBatchesNeedNoScriptCall() {
        var redis = new ScriptRedis();
        var cache = new RedisResultCache(redis, new TestCodec());
        assertEquals(0, cache.storeAsync(List.of(), Duration.ofSeconds(30), 1).join().intValue());
        assertEquals(0, cache.storeAsync(List.of(new ResultCacheEntry("a", new ExecutionResult(List.of()))), Duration.ZERO, 1).join().intValue());
        assertEquals(0, redis.setManyCalls);
        assertEquals(0, cache.lookupAsync(List.of()).join().results().size());
        assertEquals(0, redis.getManyCalls);
    }

    @Test
    void anAsyncBackendIsUsedForBatchesWithoutBlockingTheCaller() {
        var redis = new AsyncScriptRedis();
        var cache = new RedisResultCache(redis, new TestCodec());
        long generation = cache.generation(); // single-key operations stay synchronous
        redis.syncCalls = 0;

        var pending = cache.lookupAsync(List.of("a", "b"));
        assertFalse(pending.isDone());      // the server has not answered, and no thread is waiting for it
        assertEquals(0, redis.syncCalls);
        assertEquals(1, redis.pending.size());

        redis.completePending();
        assertTrue(pending.isDone());
        assertEquals(generation, pending.join().generation());
        assertNull(pending.join().results().get(0));
    }

    @Test
    void backendFailuresSurfaceAsAnUnavailableCacheOnBothPaths() {
        var failingSync = new RedisResultCache(new FailingRedis(), new TestCodec());
        var syncFailure = assertThrows(CompletionException.class, () -> failingSync.lookupAsync(List.of("a")).join());
        assertEquals("Distributed result cache unavailable.", syncFailure.getCause().getMessage());
        assertInstanceOf(IllegalStateException.class, syncFailure.getCause());

        var failingAsync = new RedisResultCache(new FailingAsyncRedis(), new TestCodec());
        var asyncFailure = assertThrows(CompletionException.class,
                () -> failingAsync.storeAsync(List.of(new ResultCacheEntry("a", new ExecutionResult(List.of()))), Duration.ofSeconds(1), 1).join());
        assertEquals("Distributed result cache unavailable.", asyncFailure.getCause().getMessage());
        assertInstanceOf(IllegalStateException.class, asyncFailure.getCause());
    }

    @Test
    void aMalformedBatchReplyIsAnErrorNeverAHit() {
        var cache = new RedisResultCache((script, keys, args) -> List.of("5"), new TestCodec());
        var failure = assertThrows(CompletionException.class, () -> cache.lookupAsync(List.of("a", "b")).join());
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("malformed"));
    }

    private static final class FailingRedis implements RedisScriptBackend {
        @Override public List<String> eval(String script, List<String> keys, List<String> args) {
            throw new IllegalStateException("connection refused");
        }
    }

    private static final class FailingAsyncRedis implements AsyncRedisScriptBackend {
        @Override public List<String> eval(String script, List<String> keys, List<String> args) {
            throw new IllegalStateException("connection refused");
        }
        @Override public CompletableFuture<List<String>> evalAsync(String script, List<String> keys, List<String> args) {
            return CompletableFuture.failedFuture(new IllegalStateException("connection refused"));
        }
    }

    /** Completes batched calls only when the test says so, to prove the caller is not blocked meanwhile. */
    private static final class AsyncScriptRedis extends ScriptRedis implements AsyncRedisScriptBackend {
        final ArrayDeque<Runnable> pending = new ArrayDeque<>();
        int syncCalls;
        @Override public synchronized List<String> eval(String script, List<String> keys, List<String> args) {
            syncCalls++;
            return super.eval(script, keys, args);
        }
        @Override public CompletableFuture<List<String>> evalAsync(String script, List<String> keys, List<String> args) {
            var future = new CompletableFuture<List<String>>();
            pending.add(() -> future.complete(super.eval(script, keys, args)));
            return future;
        }
        void completePending() { while (!pending.isEmpty()) pending.poll().run(); }
    }

    private static final class TestCodec implements RedisResultCacheCodec {
        private static final Map<String, CachedResult> results = new HashMap<>();
        private static final Map<String, ResultHandle> handles = new HashMap<>();
        private static int sequence;
        @Override public String serializeResult(CachedResult value) {
            String id = "result-" + ++sequence; results.put(id, value); return id;
        }
        @Override public CachedResult deserializeResult(String value) { return results.get(value); }
        @Override public String serializeHandle(ResultHandle value) {
            String id = "handle-" + ++sequence; handles.put(id, value); return id;
        }
        @Override public ResultHandle deserializeHandle(String value) { return handles.get(value); }
    }

    private static class ScriptRedis implements RedisScriptBackend {
        int getManyCalls, setManyCalls;
        private final Map<String, String> values = new HashMap<>();
        private final Map<String, String[]> hashes = new HashMap<>();
        @Override public synchronized List<String> eval(String script, List<String> keys, List<String> args) {
            if (script.contains("for i = 2, #KEYS do") && script.contains("reply[i]")) {
                getManyCalls++;
                values.putIfAbsent(keys.get(0), args.get(0));
                String generation = values.get(keys.get(0));
                List<String> reply = new ArrayList<>(List.of(generation));
                for (int i = 1; i < keys.size(); i++) {
                    String[] hash = hashes.get(keys.get(i));
                    reply.add(hash != null && hash[0].equals(generation) ? hash[1] : "");
                }
                return reply;
            }
            if (script.contains("for i = 2, #KEYS do") && script.contains("ARGV[i + 2]")) {
                setManyCalls++;
                values.putIfAbsent(keys.get(0), args.get(0));
                String generation = values.get(keys.get(0));
                if (!generation.equals(args.get(1))) return List.of("0");
                for (int i = 1; i < keys.size(); i++) hashes.put(keys.get(i), new String[] { generation, args.get(i + 2) });
                return List.of(Integer.toString(keys.size() - 1));
            }
            if (script.contains("return {generation}")) {
                values.putIfAbsent(keys.get(0), args.get(0));
                return List.of(values.get(keys.get(0)));
            }
            if (script.contains("local value = redis.call('HMGET', KEYS[2], 'generation', 'payload')")) {
                values.putIfAbsent(keys.get(0), args.get(0));
                String generation = values.get(keys.get(0));
                String[] hash = hashes.get(keys.get(1));
                return List.of(generation, hash != null && hash[0].equals(generation) ? hash[1] : "");
            }
            if (script.contains("if generation ~= ARGV[2] then return {'0'} end")) {
                values.putIfAbsent(keys.get(0), args.get(0));
                String generation = values.get(keys.get(0));
                if (!generation.equals(args.get(1))) return List.of("0");
                hashes.put(keys.get(1), new String[] { generation, args.get(2) });
                return List.of("1");
            }
            if (script.contains("redis.call('INCR', KEYS[1])")) {
                values.putIfAbsent(keys.get(0), args.get(0));
                long next = Long.parseLong(values.get(keys.get(0))) + 1;
                values.put(keys.get(0), Long.toString(next));
                return List.of(Long.toString(next));
            }
            if (script.contains("redis.call('GET', KEYS[1]) or ''")) {
                return List.of(values.getOrDefault(keys.get(0), ""));
            }
            if (script.contains("redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])")) {
                values.put(keys.get(0), args.get(0)); return List.of("1");
            }
            throw new IllegalArgumentException("Unexpected Redis script: " + script);
        }
    }
}
