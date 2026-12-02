package com.foundgine.providers.cache.redis;

import com.foundgine.providers.tools.mcp.redis.AsyncRedisScriptBackend;
import com.foundgine.providers.tools.mcp.redis.RedisScriptBackend;
import com.foundgine.runtime.execution.IAsyncResultCache;
import com.foundgine.runtime.execution.ResultCacheEntry;
import com.foundgine.runtime.execution.ResultCacheLookup;
import com.foundgine.runtime.execution.IResultCache.CachedResult;
import com.foundgine.runtime.execution.IResultCache.ResultHandle;
import com.foundgine.core.execution.ExecutionResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Redis/Valkey/Garnet-backed result cache shared by independently scaled Foundgine replicas.
 * Generation reads, result reads, generation-fenced writes and invalidation are atomic Lua operations.
 * Batched lookups and stores ({@link IAsyncResultCache}) use one script call per {@link #BATCH_CHUNK_SIZE} keys, issued
 * concurrently, and do not block a thread when the backend is an {@link AsyncRedisScriptBackend}.
 *
 * <p>All keys use one Redis Cluster hash tag. Invalidation is an O(1) generation increment; entries
 * from older generations are unreachable and expire by TTL. The backend must address the authoritative
 * primary. A shared namespace and compatible codec are required for replicas to exchange entries.
 */
public final class RedisResultCache implements IAsyncResultCache {
    public static final String DEFAULT_KEY_PREFIX = "{foundgine:result-cache:java}:";

    private static final String GENERATION = """
            local generation = redis.call('GET', KEYS[1])
            if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
            return {generation}
            """;
    private static final String GET_RESULT = """
            local generation = redis.call('GET', KEYS[1])
            if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
            local value = redis.call('HMGET', KEYS[2], 'generation', 'payload')
            if not value[2] or value[1] ~= generation then return {generation, ''} end
            return {generation, value[2]}
            """;
    private static final String SET_RESULT = """
            local generation = redis.call('GET', KEYS[1])
            if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
            if generation ~= ARGV[2] then return {'0'} end
            redis.call('HSET', KEYS[2], 'generation', generation, 'payload', ARGV[3])
            redis.call('PEXPIRE', KEYS[2], ARGV[4])
            return {'1'}
            """;
    // KEYS[1] generation, KEYS[2..n] results. Reply: generation, then one payload (or '') per result key.
    private static final String GET_MANY = """
            local generation = redis.call('GET', KEYS[1])
            if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
            local reply = {generation}
            for i = 2, #KEYS do
              local value = redis.call('HMGET', KEYS[i], 'generation', 'payload')
              if value[2] and value[1] == generation then reply[i] = value[2] else reply[i] = '' end
            end
            return reply
            """;
    // KEYS[1] generation, KEYS[2..n] results. ARGV: seed, observed generation, ttl ms, one payload per result key.
    private static final String SET_MANY = """
            local generation = redis.call('GET', KEYS[1])
            if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
            if generation ~= ARGV[2] then return {'0'} end
            for i = 2, #KEYS do
              redis.call('HSET', KEYS[i], 'generation', generation, 'payload', ARGV[i + 2])
              redis.call('PEXPIRE', KEYS[i], ARGV[3])
            end
            return {tostring(#KEYS - 1)}
            """;
    private static final String INVALIDATE = """
            if not redis.call('GET', KEYS[1]) then redis.call('SET', KEYS[1], ARGV[1]) end
            redis.call('INCR', KEYS[1])
            return {redis.call('GET', KEYS[1])}
            """;
    private static final String GET_HANDLE = "return {redis.call('GET', KEYS[1]) or ''}";
    private static final String SET_HANDLE = "redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2]); return {'1'}";
    private static final java.security.SecureRandom GENERATION_RANDOM = new java.security.SecureRandom();

    /** Keys per script call, so a very large batch cannot monopolise the single-threaded server. */
    public static final int BATCH_CHUNK_SIZE = 100;

    private final RedisScriptBackend backend;
    private final RedisResultCacheCodec codec;
    private final String prefix;
    private final String generationKey;

    public RedisResultCache(RedisScriptBackend backend, RedisResultCacheCodec codec) {
        this(backend, codec, DEFAULT_KEY_PREFIX);
    }

    public RedisResultCache(RedisScriptBackend backend, RedisResultCacheCodec codec, String keyPrefix) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.codec = Objects.requireNonNull(codec, "codec");
        if (keyPrefix == null || keyPrefix.isBlank()) throw new IllegalArgumentException("keyPrefix must not be blank.");
        if (!keyPrefix.contains("{") || !keyPrefix.contains("}"))
            throw new IllegalArgumentException("Redis Cluster-compatible prefixes must contain a shared hash tag.");
        this.prefix = keyPrefix;
        this.generationKey = prefix + "generation";
    }

    @Override public long generation() {
        return parseLong(run(GENERATION, List.of(generationKey), List.of(newGenerationSeed())), "generation");
    }

    @Override public CachedResult tryGetResult(String key) {
        requireKey(key);
        List<String> reply = run(GET_RESULT, List.of(generationKey, resultKey(key)), List.of(newGenerationSeed()));
        if (reply.size() != 2) throw new IllegalStateException("Redis result cache returned a malformed result lookup.");
        if (reply.get(1).isEmpty()) return null;
        CachedResult result = codec.deserializeResult(reply.get(1));
        return result.expiresAt().isAfter(Instant.now()) ? result : null;
    }

    @Override public boolean trySetResult(String key, ExecutionResult result, Duration ttl, long observedGeneration) {
        requireKey(key);
        Objects.requireNonNull(result, "result");
        if (ttl == null || ttl.isZero() || ttl.isNegative()) return false;
        Instant now = Instant.now();
        String payload = codec.serializeResult(new CachedResult(result, now, now.plus(ttl)));
        return "1".equals(first(run(SET_RESULT, List.of(generationKey, resultKey(key)),
                List.of(newGenerationSeed(), Long.toString(observedGeneration), payload, millis(ttl)))));
    }

    @Override public CompletableFuture<ResultCacheLookup> lookupAsync(List<String> keys) {
        if (keys == null) throw new IllegalArgumentException("keys is required");
        try {
            if (keys.isEmpty()) return CompletableFuture.completedFuture(new ResultCacheLookup(generation(), List.of()));

            List<CompletableFuture<List<String>>> chunks = new ArrayList<>();
            for (int start = 0; start < keys.size(); start += BATCH_CHUNK_SIZE) {
                List<String> scriptKeys = new ArrayList<>();
                scriptKeys.add(generationKey);
                for (int i = start; i < Math.min(keys.size(), start + BATCH_CHUNK_SIZE); i++) {
                    requireKey(keys.get(i));
                    scriptKeys.add(resultKey(keys.get(i)));
                }
                chunks.add(runAsync(GET_MANY, scriptKeys, List.of(newGenerationSeed())));
            }
            return CompletableFuture.allOf(chunks.toArray(new CompletableFuture[0])).thenApply(ignored -> {
                List<CachedResult> results = new ArrayList<>(keys.size());
                long generation = Long.MAX_VALUE;
                int offset = 0;
                for (CompletableFuture<List<String>> chunk : chunks) {
                    List<String> reply = chunk.join();
                    int expected = Math.min(BATCH_CHUNK_SIZE, keys.size() - offset);
                    if (reply.size() != expected + 1)
                        throw new IllegalStateException("Redis result cache returned a malformed batch lookup.");
                    // The oldest generation seen: if an invalidation landed between chunks, later stores are rejected.
                    generation = Math.min(generation, parseLong(reply, "generation"));
                    for (int i = 0; i < expected; i++) {
                        String payload = reply.get(i + 1);
                        CachedResult cached = payload.isEmpty() ? null : codec.deserializeResult(payload);
                        results.add(cached != null && cached.expiresAt().isAfter(Instant.now()) ? cached : null);
                    }
                    offset += expected;
                }
                return new ResultCacheLookup(generation, results);
            });
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override public CompletableFuture<Integer> storeAsync(List<ResultCacheEntry> entries, Duration ttl,
            long observedGeneration) {
        if (entries == null) throw new IllegalArgumentException("entries is required");
        if (ttl == null || ttl.isZero() || ttl.isNegative() || entries.isEmpty()) return CompletableFuture.completedFuture(0);
        try {
            Instant now = Instant.now();
            List<CompletableFuture<List<String>>> chunks = new ArrayList<>();
            for (int start = 0; start < entries.size(); start += BATCH_CHUNK_SIZE) {
                List<String> scriptKeys = new ArrayList<>();
                scriptKeys.add(generationKey);
                List<String> args = new ArrayList<>(List.of(newGenerationSeed(), Long.toString(observedGeneration), millis(ttl)));
                for (int i = start; i < Math.min(entries.size(), start + BATCH_CHUNK_SIZE); i++) {
                    scriptKeys.add(resultKey(entries.get(i).key()));
                    args.add(codec.serializeResult(new CachedResult(entries.get(i).result(), now, now.plus(ttl))));
                }
                chunks.add(runAsync(SET_MANY, scriptKeys, args));
            }
            return CompletableFuture.allOf(chunks.toArray(new CompletableFuture[0])).thenApply(ignored -> {
                int stored = 0;
                for (CompletableFuture<List<String>> chunk : chunks) stored += Integer.parseInt(first(chunk.join()));
                return stored;
            });
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override public ResultHandle tryGetHandle(String token) {
        requireKey(token);
        String payload = first(run(GET_HANDLE, List.of(handleKey(token)), List.of()));
        if (payload.isEmpty()) return null;
        ResultHandle handle = codec.deserializeHandle(payload);
        return handle.expiresAt().isAfter(Instant.now()) ? handle : null;
    }

    @Override public void setHandle(String token, ResultHandle handle, Duration ttl) {
        requireKey(token);
        Objects.requireNonNull(handle, "handle");
        if (ttl == null || ttl.isZero() || ttl.isNegative()) return;
        ResultHandle expiring = new ResultHandle(handle.request(), handle.partition(), Instant.now().plus(ttl));
        run(SET_HANDLE, List.of(handleKey(token)), List.of(codec.serializeHandle(expiring), millis(ttl)));
    }

    @Override public void invalidateAll() {
        parseLong(run(INVALIDATE, List.of(generationKey), List.of(newGenerationSeed())), "invalidation generation");
    }

    private String resultKey(String key) { return prefix + "result:" + hash(key); }
    private String handleKey(String token) { return prefix + "handle:" + hash(token); }
    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static String newGenerationSeed() {
        long seed = GENERATION_RANDOM.nextLong() & ((1L << 52) - 1);
        return Long.toString(seed == 0 ? 1 : seed);
    }
    private static String millis(Duration ttl) { return Long.toString(Math.max(1L, ttl.toMillis())); }
    private static void requireKey(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("key must not be blank.");
    }
    private static String first(List<String> reply) {
        if (reply == null || reply.isEmpty()) throw new IllegalStateException("Redis result cache returned an empty reply.");
        return reply.get(0);
    }
    private static long parseLong(List<String> reply, String field) {
        try {
            long value = Long.parseLong(first(reply));
            if (value < 0) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) { throw new IllegalStateException("Redis result cache returned an invalid " + field + ".", e); }
    }
    private List<String> run(String script, List<String> keys, List<String> args) {
        try { return backend.eval(script, keys, args); }
        catch (RuntimeException e) { throw new IllegalStateException("Distributed result cache unavailable.", e); }
    }
    private CompletableFuture<List<String>> runAsync(String script, List<String> keys, List<String> args) {
        CompletableFuture<List<String>> call;
        try {
            call = backend instanceof AsyncRedisScriptBackend asynchronous
                    ? asynchronous.evalAsync(script, keys, args)
                    : CompletableFuture.completedFuture(backend.eval(script, keys, args));
        } catch (RuntimeException e) {
            call = CompletableFuture.failedFuture(e);
        }
        return call.handle((reply, failure) -> {
            if (failure == null) return reply;
            Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            throw new IllegalStateException("Distributed result cache unavailable.", cause);
        });
    }
}
