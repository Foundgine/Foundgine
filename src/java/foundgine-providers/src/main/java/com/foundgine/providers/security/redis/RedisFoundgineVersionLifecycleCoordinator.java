package com.foundgine.providers.security.redis;

import com.foundgine.providers.tools.mcp.redis.RedisScriptBackend;
import com.foundgine.runtime.semantics.FoundgineModelLifecycleState;
import com.foundgine.runtime.semantics.FoundgineVersionLifecycleSnapshot;
import com.foundgine.runtime.semantics.IFoundgineVersionLifecycleCoordinator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Redis/Valkey/Garnet-backed cluster-wide version admission and execution lease coordinator. */
public final class RedisFoundgineVersionLifecycleCoordinator implements IFoundgineVersionLifecycleCoordinator {
    // Every script (except RELEASE) starts with the same prelude. A version whose state is missing while its
    // "initialized" marker exists, or whose state/epoch is malformed, fails closed instead of reverting to ACTIVE/1.
    // State names are stored upper-case (the Java and C# SDKs share keys); legacy mixed-case values are accepted on read.
    // Transitions only move forward (ACTIVE -> RETIRING -> RETIRED) and the epoch only increases.
    private static final String SNAPSHOT = """
            local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
            local state=redis.call('HGET',KEYS[1],'state'); local epoch=redis.call('HGET',KEYS[1],'epoch')
            local initialized=redis.call('EXISTS',KEYS[4])==1
            if not state and not epoch then
              if initialized then return {'ERR','Lifecycle state is missing for an initialized version; failing closed.'} end
              state='ACTIVE'; epoch='1'
              redis.call('HSET',KEYS[1],'state',state,'epoch',epoch); redis.call('SET',KEYS[4],'1')
            else
              if not state or not epoch then return {'ERR','Lifecycle state is incomplete; failing closed.'} end
              state=string.upper(state)
              local n=tonumber(epoch)
              if (state~='ACTIVE' and state~='RETIRING' and state~='RETIRED') or not n or n<1 or n~=math.floor(n) then
                return {'ERR','Lifecycle state is invalid; failing closed.'}
              end
              epoch=string.format('%.0f',n)
              if not initialized then redis.call('SET',KEYS[4],'1') end
            end
            local expired=redis.call('ZRANGEBYSCORE',KEYS[2],'-inf',now)
            for _,id in ipairs(expired) do redis.call('HDEL',KEYS[3],id) end
            if #expired>0 then redis.call('ZREMRANGEBYSCORE',KEYS[2],'-inf',now) end
            return {state,epoch,tostring(redis.call('ZCARD',KEYS[2]))}
            """;
    private static final String ACQUIRE = """
            local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
            local state=redis.call('HGET',KEYS[1],'state'); local epoch=redis.call('HGET',KEYS[1],'epoch')
            local initialized=redis.call('EXISTS',KEYS[4])==1
            if not state and not epoch then
              if initialized then return {'ERR','Lifecycle state is missing for an initialized version; failing closed.'} end
              state='ACTIVE'; epoch='1'
              redis.call('HSET',KEYS[1],'state',state,'epoch',epoch); redis.call('SET',KEYS[4],'1')
            else
              if not state or not epoch then return {'ERR','Lifecycle state is incomplete; failing closed.'} end
              state=string.upper(state)
              local n=tonumber(epoch)
              if (state~='ACTIVE' and state~='RETIRING' and state~='RETIRED') or not n or n<1 or n~=math.floor(n) then
                return {'ERR','Lifecycle state is invalid; failing closed.'}
              end
              epoch=string.format('%.0f',n)
              if not initialized then redis.call('SET',KEYS[4],'1') end
            end
            local expired=redis.call('ZRANGEBYSCORE',KEYS[2],'-inf',now)
            for _,id in ipairs(expired) do redis.call('HDEL',KEYS[3],id) end
            if #expired>0 then redis.call('ZREMRANGEBYSCORE',KEYS[2],'-inf',now) end
            if state~='ACTIVE' then return {'ERR','Version is '..state..' and cannot admit executions.'} end
            if redis.call('ZSCORE',KEYS[2],ARGV[1]) then return {'ERR','Lease identifier is already in use.'} end
            redis.call('ZADD',KEYS[2],now+tonumber(ARGV[2]),ARGV[1]); redis.call('HSET',KEYS[3],ARGV[1],epoch)
            return {'OK',epoch}
            """;
    private static final String RENEW = """
            local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
            local state=redis.call('HGET',KEYS[1],'state'); local epoch=redis.call('HGET',KEYS[1],'epoch')
            local initialized=redis.call('EXISTS',KEYS[4])==1
            if not state and not epoch then
              if initialized then return {'ERR','Lifecycle state is missing for an initialized version; failing closed.'} end
              state='ACTIVE'; epoch='1'
              redis.call('HSET',KEYS[1],'state',state,'epoch',epoch); redis.call('SET',KEYS[4],'1')
            else
              if not state or not epoch then return {'ERR','Lifecycle state is incomplete; failing closed.'} end
              state=string.upper(state)
              local n=tonumber(epoch)
              if (state~='ACTIVE' and state~='RETIRING' and state~='RETIRED') or not n or n<1 or n~=math.floor(n) then
                return {'ERR','Lifecycle state is invalid; failing closed.'}
              end
              epoch=string.format('%.0f',n)
              if not initialized then redis.call('SET',KEYS[4],'1') end
            end
            local score=redis.call('ZSCORE',KEYS[2],ARGV[1]); local leaseEpoch=redis.call('HGET',KEYS[3],ARGV[1])
            if not score or tonumber(score)<=now or not leaseEpoch or leaseEpoch~=ARGV[2] then
              if score and tonumber(score)<=now then redis.call('ZREM',KEYS[2],ARGV[1]); redis.call('HDEL',KEYS[3],ARGV[1]) end
              return {'0'}
            end
            if state~='ACTIVE' and state~='RETIRING' then return {'0'} end
            redis.call('ZADD',KEYS[2],now+tonumber(ARGV[3]),ARGV[1]); return {'1'}
            """;
    private static final String RELEASE = """
            local leaseEpoch=redis.call('HGET',KEYS[3],ARGV[1])
            if leaseEpoch and leaseEpoch==ARGV[2] then redis.call('ZREM',KEYS[2],ARGV[1]); redis.call('HDEL',KEYS[3],ARGV[1]) end
            return {'1'}
            """;
    private static final String BEGIN_RETIREMENT = """
            local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
            local state=redis.call('HGET',KEYS[1],'state'); local epoch=redis.call('HGET',KEYS[1],'epoch')
            local initialized=redis.call('EXISTS',KEYS[4])==1
            if not state and not epoch then
              if initialized then return {'ERR','Lifecycle state is missing for an initialized version; failing closed.'} end
              state='ACTIVE'; epoch='1'
              redis.call('HSET',KEYS[1],'state',state,'epoch',epoch); redis.call('SET',KEYS[4],'1')
            else
              if not state or not epoch then return {'ERR','Lifecycle state is incomplete; failing closed.'} end
              state=string.upper(state)
              local n=tonumber(epoch)
              if (state~='ACTIVE' and state~='RETIRING' and state~='RETIRED') or not n or n<1 or n~=math.floor(n) then
                return {'ERR','Lifecycle state is invalid; failing closed.'}
              end
              epoch=string.format('%.0f',n)
              if not initialized then redis.call('SET',KEYS[4],'1') end
            end
            if state=='ACTIVE' then state='RETIRING'; epoch=string.format('%.0f',tonumber(epoch)+1); redis.call('HSET',KEYS[1],'state',state,'epoch',epoch) end
            return {state,epoch}
            """;
    private static final String COMPLETE_RETIREMENT = """
            local t=redis.call('TIME'); local now=t[1]*1000+math.floor(t[2]/1000)
            local state=redis.call('HGET',KEYS[1],'state'); local epoch=redis.call('HGET',KEYS[1],'epoch')
            local initialized=redis.call('EXISTS',KEYS[4])==1
            if not state and not epoch then
              if initialized then return {'ERR','Lifecycle state is missing for an initialized version; failing closed.'} end
              state='ACTIVE'; epoch='1'
              redis.call('HSET',KEYS[1],'state',state,'epoch',epoch); redis.call('SET',KEYS[4],'1')
            else
              if not state or not epoch then return {'ERR','Lifecycle state is incomplete; failing closed.'} end
              state=string.upper(state)
              local n=tonumber(epoch)
              if (state~='ACTIVE' and state~='RETIRING' and state~='RETIRED') or not n or n<1 or n~=math.floor(n) then
                return {'ERR','Lifecycle state is invalid; failing closed.'}
              end
              epoch=string.format('%.0f',n)
              if not initialized then redis.call('SET',KEYS[4],'1') end
            end
            local expired=redis.call('ZRANGEBYSCORE',KEYS[2],'-inf',now)
            for _,id in ipairs(expired) do redis.call('HDEL',KEYS[3],id) end
            if #expired>0 then redis.call('ZREMRANGEBYSCORE',KEYS[2],'-inf',now) end
            if state=='RETIRED' then return {'OK'} end
            if state~='RETIRING' or epoch~=ARGV[1] then return {'ERR','Lifecycle state or fencing epoch changed during retirement.'} end
            local count=redis.call('ZCARD',KEYS[2])
            if count~=0 then return {'ERR','Version still has '..count..' distributed lease(s).'} end
            redis.call('HSET',KEYS[1],'state','RETIRED'); return {'OK'}
            """;

    private final RedisScriptBackend backend;
    private final Set<String> versions;
    private final String prefix;

    public RedisFoundgineVersionLifecycleCoordinator(RedisScriptBackend backend, Set<String> versions) {
        this(backend, versions, "foundgine:");
    }

    public RedisFoundgineVersionLifecycleCoordinator(RedisScriptBackend backend, Set<String> versions, String keyPrefix) {
        this.backend = Objects.requireNonNull(backend, "backend");
        if (versions == null || versions.stream().noneMatch(v -> v != null && !v.isBlank())) throw new IllegalArgumentException("At least one version is required.");
        if (keyPrefix == null || keyPrefix.isBlank() || keyPrefix.indexOf('{') >= 0 || keyPrefix.indexOf('}') >= 0)
            throw new IllegalArgumentException("Key prefix must be non-blank and must not contain Redis Cluster hash-tag braces.");
        this.versions = versions.stream().filter(v -> v != null && !v.isBlank())
                .map(v -> v.toUpperCase(java.util.Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        this.prefix = keyPrefix.replaceAll(":$", "") + ":version-lifecycle:";
    }

    @Override public FoundgineVersionLifecycleSnapshot getSnapshot(String version) {
        List<String> r = run(SNAPSHOT, keys(version), List.of());
        ensureNotError(r);
        if (r.size() != 3) throw invalid();
        return new FoundgineVersionLifecycleSnapshot(parseState(r.get(0)), number(r.get(1)), Math.toIntExact(number(r.get(2))));
    }
    @Override public long acquireLease(String version, String leaseId, Duration leaseDuration) {
        validate(leaseId, leaseDuration);
        List<String> r = run(ACQUIRE, keys(version), List.of(leaseId, millis(leaseDuration)));
        ensureOk(r); if (r.size() != 2) throw invalid(); return number(r.get(1));
    }
    @Override public boolean renewLease(String version, String leaseId, long fencingEpoch, Duration leaseDuration) {
        validate(leaseId, leaseDuration);
        List<String> r = run(RENEW, keys(version), List.of(leaseId, Long.toString(fencingEpoch), millis(leaseDuration)));
        return r.size() == 1 && "1".equals(r.get(0));
    }
    @Override public void releaseLease(String version, String leaseId, long fencingEpoch) {
        if (leaseId == null || leaseId.isBlank()) throw new IllegalArgumentException("Lease identifier is required.");
        List<String> r = run(RELEASE, keys(version), List.of(leaseId, Long.toString(fencingEpoch)));
        if (r.size() != 1 || !"1".equals(r.get(0))) throw invalid();
    }
    @Override public long beginRetirement(String version) {
        List<String> r = run(BEGIN_RETIREMENT, keys(version), List.of());
        ensureNotError(r);
        if (r.size() != 2) throw invalid(); return number(r.get(1));
    }
    @Override public void completeRetirement(String version, long fencingEpoch) {
        ensureOk(run(COMPLETE_RETIREMENT, keys(version), List.of(Long.toString(fencingEpoch))));
    }

    private List<String> keys(String version) {
        if (version == null || version.isBlank() || !versions.contains(version.toUpperCase(java.util.Locale.ROOT))) throw new IllegalArgumentException("Unknown version '" + version + "'.");
        String root = prefix + "{" + hash(version.toUpperCase(java.util.Locale.ROOT)) + "}:";
        return List.of(root + "state", root + "leases", root + "lease-epochs", root + "initialized");
    }
    private List<String> run(String script, List<String> keys, List<String> args) {
        try { return backend.eval(script, keys, args); }
        catch (RuntimeException e) { throw new IllegalStateException("Redis version lifecycle coordinator unavailable; failing closed.", e); }
    }
    private static void ensureNotError(List<String> r) {
        if (!r.isEmpty() && "ERR".equals(r.get(0))) throw new IllegalStateException(r.size() > 1 ? r.get(1) : "Redis lifecycle operation failed.");
    }
    private static void ensureOk(List<String> r) {
        if (r.isEmpty()) throw invalid();
        if ("ERR".equals(r.get(0))) throw new IllegalStateException(r.size() > 1 ? r.get(1) : "Redis lifecycle operation failed.");
        if (!"OK".equals(r.get(0))) throw invalid();
    }
    private static FoundgineModelLifecycleState parseState(String s) {
        return switch (s.toUpperCase(java.util.Locale.ROOT)) { case "ACTIVE" -> FoundgineModelLifecycleState.ACTIVE; case "RETIRING" -> FoundgineModelLifecycleState.RETIRING; case "RETIRED" -> FoundgineModelLifecycleState.RETIRED; default -> throw invalid(); };
    }
    private static long number(String s) { try { long n = Long.parseLong(s); if (n < 0) throw new NumberFormatException(); return n; } catch (RuntimeException e) { throw invalid(); } }
    private static String millis(Duration d) { long ms; try { ms = Math.max(1, d.toMillis()); } catch (ArithmeticException e) { throw new IllegalArgumentException("Lease duration is too large.", e); } if (ms > Integer.MAX_VALUE) throw new IllegalArgumentException("Lease duration is too large."); return Long.toString(ms); }
    private static void validate(String id, Duration d) { if (id == null || id.isBlank()) throw new IllegalArgumentException("Lease identifier is required."); if (d == null || d.isZero() || d.isNegative()) throw new IllegalArgumentException("Lease duration must be positive."); millis(d); }
    private static String hash(String value) {
        try { return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static IllegalStateException invalid() { return new IllegalStateException("Redis returned an invalid version lifecycle response."); }
}
