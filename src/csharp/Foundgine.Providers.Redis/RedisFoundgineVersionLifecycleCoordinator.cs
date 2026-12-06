using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime.Semantics;

namespace Foundgine.Providers.Redis;

/// <summary>Redis/Valkey/Garnet-backed cluster-wide version admission and lease coordinator.</summary>
/// <remarks>All state transitions are atomic Lua scripts and use Redis TIME. Each version has its own Cluster hash slot.
/// Configure Redis persistence/replication according to the durability required by deployment lifecycle operations.</remarks>
public sealed class RedisFoundgineVersionLifecycleCoordinator : IFoundgineVersionLifecycleCoordinator
{
    // Every script (except RELEASE) starts with the same prelude. A version whose state is missing while its
    // "initialized" marker exists, or whose state/epoch is malformed, fails closed instead of reverting to ACTIVE/1.
    // State names are stored upper-case (the Java and C# SDKs share keys); legacy mixed-case values are accepted on read.
    // Transitions only move forward (ACTIVE -> RETIRING -> RETIRED) and the epoch only increases.
    private const string SnapshotScript = """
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
    private const string AcquireScript = """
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
    private const string RenewScript = """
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
    private const string ReleaseScript = """
        local leaseEpoch=redis.call('HGET',KEYS[3],ARGV[1])
        if leaseEpoch and leaseEpoch==ARGV[2] then redis.call('ZREM',KEYS[2],ARGV[1]); redis.call('HDEL',KEYS[3],ARGV[1]) end
        return {'1'}
        """;
    private const string BeginRetirementScript = """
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
    private const string CompleteRetirementScript = """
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

    private readonly IRedisScriptBackend _backend;
    private readonly HashSet<string> _versions;
    private readonly string _prefix;

    public RedisFoundgineVersionLifecycleCoordinator(IRedisScriptBackend backend, IEnumerable<string> versions,
        string keyPrefix = "foundgine:")
    {
        _backend = backend ?? throw new ArgumentNullException(nameof(backend));
        ArgumentNullException.ThrowIfNull(versions);
        if (string.IsNullOrWhiteSpace(keyPrefix) || keyPrefix.Contains('{') || keyPrefix.Contains('}'))
            throw new ArgumentException("Key prefix must be non-blank and must not contain Redis Cluster hash-tag braces.", nameof(keyPrefix));
        _prefix = keyPrefix.TrimEnd(':') + ":version-lifecycle:";
        _versions = new HashSet<string>(versions.Where(v => !string.IsNullOrWhiteSpace(v)), StringComparer.OrdinalIgnoreCase);
        if (_versions.Count == 0) throw new ArgumentException("At least one version is required.", nameof(versions));
    }

    public FoundgineVersionLifecycleSnapshot GetSnapshot(string version)
    {
        var r = Run(SnapshotScript, Keys(version), []);
        EnsureNotError(r);
        if (r.Count != 3) throw InvalidReply();
        return new(ParseState(r[0]), ParseLong(r[1]), checked((int)ParseLong(r[2])));
    }
    public long AcquireLease(string version, string leaseId, TimeSpan leaseDuration)
    {
        ValidateLease(leaseId, leaseDuration);
        var r = Run(AcquireScript, Keys(version), [leaseId, DurationMs(leaseDuration)]);
        EnsureOk(r); return ParseLong(r[1]);
    }
    public bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration)
    {
        ValidateLease(leaseId, leaseDuration);
        var r = Run(RenewScript, Keys(version), [leaseId, fencingEpoch.ToString(CultureInfo.InvariantCulture), DurationMs(leaseDuration)]);
        return r.Count == 1 && r[0] == "1";
    }
    public void ReleaseLease(string version, string leaseId, long fencingEpoch)
    { if (string.IsNullOrWhiteSpace(leaseId)) throw new ArgumentException("Lease identifier is required.", nameof(leaseId)); var r = Run(ReleaseScript, Keys(version), [leaseId, fencingEpoch.ToString(CultureInfo.InvariantCulture)]); if (r.Count != 1 || r[0] != "1") throw InvalidReply(); }
    public long BeginRetirement(string version)
    { var r = Run(BeginRetirementScript, Keys(version), []); EnsureNotError(r); if (r.Count != 2) throw InvalidReply(); return ParseLong(r[1]); }
    public void CompleteRetirement(string version, long fencingEpoch)
    { EnsureOk(Run(CompleteRetirementScript, Keys(version), [fencingEpoch.ToString(CultureInfo.InvariantCulture)])); }

    private string[] Keys(string version)
    {
        if (string.IsNullOrWhiteSpace(version) || !_versions.Contains(version)) throw new KeyNotFoundException($"Unknown version '{version}'.");
        var hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(version.ToUpperInvariant())));
        var root = _prefix + "{" + hash + "}:";
        return [root + "state", root + "leases", root + "lease-epochs", root + "initialized"];
    }
    private IReadOnlyList<string> Run(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
    { try { return _backend.Eval(script, keys, args); } catch (Exception ex) { throw new InvalidOperationException("Redis version lifecycle coordinator unavailable; failing closed.", ex); } }
    private static void EnsureNotError(IReadOnlyList<string> r)
    { if (r.Count > 0 && r[0] == "ERR") throw new InvalidOperationException(r.Count > 1 ? r[1] : "Redis lifecycle operation failed."); }
    private static void EnsureOk(IReadOnlyList<string> r) { if (r.Count == 0) throw InvalidReply(); if (r[0] == "ERR") throw new InvalidOperationException(r.Count > 1 ? r[1] : "Redis lifecycle operation failed."); if (r[0] != "OK") throw InvalidReply(); }
    private static FoundgineModelLifecycleState ParseState(string s) => s.ToUpperInvariant() switch { "ACTIVE" => FoundgineModelLifecycleState.Active, "RETIRING" => FoundgineModelLifecycleState.Retiring, "RETIRED" => FoundgineModelLifecycleState.Retired, _ => throw InvalidReply() };
    private static long ParseLong(string s) => long.TryParse(s, NumberStyles.None, CultureInfo.InvariantCulture, out var v) && v >= 0 ? v : throw InvalidReply();
    private static string DurationMs(TimeSpan d) { var ms = Math.Ceiling(d.TotalMilliseconds); if (ms < 1 || ms > int.MaxValue) throw new ArgumentOutOfRangeException(nameof(d)); return ((long)ms).ToString(CultureInfo.InvariantCulture); }
    private static void ValidateLease(string id, TimeSpan d) { if (string.IsNullOrWhiteSpace(id)) throw new ArgumentException("Lease identifier is required.", nameof(id)); _ = DurationMs(d); }
    private static InvalidOperationException InvalidReply() => new("Redis returned an invalid version lifecycle response.");
}
