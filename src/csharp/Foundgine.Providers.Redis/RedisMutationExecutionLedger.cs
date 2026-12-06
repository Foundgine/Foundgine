using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime.Recovery;

namespace Foundgine.Providers.Redis;

/// <summary>
/// Mutation execution ledger and recovery-lease store on a Redis-protocol server (Redis, Valkey). Every operation is one Lua
/// script, so create, version compare-and-set and the lease fence are each atomic on the server, and lease expiry is judged
/// by the server's clock (<c>TIME</c>), never by a replica's. Key layout and scripts are identical to the Java
/// <c>RedisMutationExecutionLedger</c>, so Java and .NET replicas can share one server.
/// </summary>
/// <remarks>
/// <para><b>Durability is the deployment's job.</b> A ledger record is the write-ahead intent for a mutation and a lease epoch is
/// a fencing token. If the server acknowledges a write and then loses it (asynchronous replication followed by a failover, or a
/// restart without append-only persistence with <c>appendfsync always</c>), a mutation can be executed twice or a stale owner
/// can pass the fence. Run it on a single primary with AOF <c>appendfsync always</c>, or accept that weaker guarantee knowingly.
/// PostgreSQL remains the recommended ledger where that matters. See <c>docs/REDIS-LEDGER.md</c>.</para>
/// <para>All keys share the hash tag in the default prefix, so the scripts are valid on a Redis Cluster. A custom prefix must keep
/// its own <c>{tag}</c> for the same reason. Lease hashes are never deleted, so an epoch cannot restart from 1; remove them
/// yourself once their request is old.</para>
/// </remarks>
public sealed class RedisMutationExecutionLedger : IMutationExecutionLedger, IMutationRecoveryLeaseStore
{
    public const string DefaultKeyPrefix = "{foundgine:mutation-ledger}:";

    /// <summary>KEYS: record, request index, unresolved set. ARGV: identity hash, request id, state, started ms, audit 0/1, json.</summary>
    internal const string CreateScript = """
local function unresolved(state, audit)
  return state == 'STARTED' or state == 'IN_DOUBT' or (state == 'COMMITTED' and audit == '0')
end
if redis.call('EXISTS', KEYS[1]) == 1 then
  return {'0', redis.call('HGET', KEYS[1], 'json')}
end
redis.call('HSET', KEYS[1], 'version', '1', 'state', ARGV[3], 'started', ARGV[4], 'audit', ARGV[5],
  'request_id', ARGV[2], 'json', ARGV[6])
redis.call('SET', KEYS[2], ARGV[1])
if unresolved(ARGV[3], ARGV[5]) then redis.call('ZADD', KEYS[3], ARGV[4], ARGV[1]) end
return {'1'}
""";

    /// <summary>KEYS: record, unresolved set, lease. ARGV: expected version, next version, request id, state, started ms, audit 0/1, json, key prefix, identity hash, fenced 0/1, lease owner, lease epoch, lease request id.</summary>
    internal const string UpdateScript = """
if redis.replicate_commands then pcall(redis.replicate_commands) end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local function unresolved(state, audit)
  return state == 'STARTED' or state == 'IN_DOUBT' or (state == 'COMMITTED' and audit == '0')
end
local current = redis.call('HGET', KEYS[1], 'version')
if not current or current ~= ARGV[1] then return {'0'} end
local oldRequest = redis.call('HGET', KEYS[1], 'request_id')
if ARGV[10] == '1' then
  if oldRequest ~= ARGV[13] then return {'0'} end
  local lease = redis.call('HMGET', KEYS[3], 'owner', 'epoch', 'expires')
  if not lease[1] or lease[1] ~= ARGV[11] or lease[2] ~= ARGV[12] or tonumber(lease[3]) <= now then
    return {'0'}
  end
end
redis.call('HSET', KEYS[1], 'version', ARGV[2], 'state', ARGV[4], 'started', ARGV[5], 'audit', ARGV[6],
  'request_id', ARGV[3], 'json', ARGV[7])
if oldRequest ~= ARGV[3] then
  redis.call('DEL', ARGV[8] .. 'req:' .. oldRequest)
  redis.call('SET', ARGV[8] .. 'req:' .. ARGV[3], ARGV[9])
end
if unresolved(ARGV[4], ARGV[6]) then redis.call('ZADD', KEYS[2], ARGV[5], ARGV[9])
else redis.call('ZREM', KEYS[2], ARGV[9]) end
return {'1'}
""";

    /// <summary>KEYS: record.</summary>
    internal const string FindScript = """
return {redis.call('HGET', KEYS[1], 'json') or ''}
""";

    /// <summary>KEYS: request index. ARGV: key prefix.</summary>
    internal const string FindByRequestScript = """
local id = redis.call('GET', KEYS[1])
if not id then return {''} end
return {redis.call('HGET', ARGV[1] .. 'rec:' .. id, 'json') or ''}
""";

    /// <summary>KEYS: unresolved set. ARGV: limit, key prefix.</summary>
    internal const string ListUnresolvedScript = """
local out = {}
for _, id in ipairs(redis.call('ZRANGE', KEYS[1], 0, tonumber(ARGV[1]) - 1)) do
  local json = redis.call('HGET', ARGV[2] .. 'rec:' .. id, 'json')
  if json then out[#out + 1] = json end
end
return out
""";

    /// <summary>KEYS: lease. ARGV: owner, duration ms. Reply: 1, epoch, expires ms, or 0.</summary>
    internal const string AcquireScript = """
if redis.replicate_commands then pcall(redis.replicate_commands) end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local expires = redis.call('HGET', KEYS[1], 'expires')
if expires and tonumber(expires) > now then return {'0'} end
local epoch = redis.call('HINCRBY', KEYS[1], 'epoch', 1)
local until_ms = now + tonumber(ARGV[2])
redis.call('HSET', KEYS[1], 'owner', ARGV[1], 'expires', string.format('%.0f', until_ms))
return {'1', tostring(epoch), string.format('%.0f', until_ms)}
""";

    /// <summary>KEYS: lease. ARGV: owner, epoch, duration ms.</summary>
    internal const string RenewScript = """
if redis.replicate_commands then pcall(redis.replicate_commands) end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local lease = redis.call('HMGET', KEYS[1], 'owner', 'epoch', 'expires')
if not lease[1] or lease[1] ~= ARGV[1] or lease[2] ~= ARGV[2] or tonumber(lease[3]) <= now then
  return {'0'}
end
local until_ms = now + tonumber(ARGV[3])
redis.call('HSET', KEYS[1], 'expires', string.format('%.0f', until_ms))
return {'1', string.format('%.0f', until_ms)}
""";

    /// <summary>KEYS: lease. ARGV: owner, epoch.</summary>
    internal const string ReleaseScript = """
if redis.replicate_commands then pcall(redis.replicate_commands) end
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local lease = redis.call('HMGET', KEYS[1], 'owner', 'epoch')
if lease[1] == ARGV[1] and lease[2] == ARGV[2] then
  redis.call('HSET', KEYS[1], 'expires', string.format('%.0f', now))
end
return {'1'}
""";

    private readonly IRedisScriptBackend _backend;
    private readonly string _prefix;

    public RedisMutationExecutionLedger(IRedisScriptBackend backend, string keyPrefix = DefaultKeyPrefix)
    {
        _backend = backend ?? throw new ArgumentNullException(nameof(backend));
        if (string.IsNullOrWhiteSpace(keyPrefix) || keyPrefix.Any(char.IsWhiteSpace))
            throw new ArgumentException("keyPrefix must be non-empty and contain no whitespace.", nameof(keyPrefix));
        _prefix = keyPrefix;
    }

    // ---- ledger ----

    public async ValueTask<MutationLedgerCreateResult> TryCreateAsync(MutationExecutionRecord record, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(record);
        var stored = record.WithVersion(1);
        var hash = Hash(record.Identity);
        var reply = await RunAsync(CreateScript, [RecordKey(hash), RequestKey(stored.RequestId), UnresolvedKey],
            [hash, stored.RequestId, stored.State.ToWireName(), Millis(stored.StartedAt), Flag(stored.AuditAcknowledged),
                MutationExecutionRecordJson.ToJson(stored)], cancellationToken).ConfigureAwait(false);
        if (First(reply) == "1") return new MutationLedgerCreateResult(true, stored);
        var json = reply.Count > 1 ? reply[1] : "";
        if (string.IsNullOrEmpty(json)) throw new MutationLedgerException("The conflicting mutation ledger identity disappeared.");
        return new MutationLedgerCreateResult(false, Parse(json));
    }

    public ValueTask<MutationExecutionRecord?> TryUpdateAsync(long expectedVersion, MutationExecutionRecord updated, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(updated);
        return UpdateAsync(expectedVersion, updated, null, cancellationToken);
    }

    public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string idempotencyKey, CancellationToken cancellationToken = default)
        => FindAsync(tenant, subject, idempotencyKey, null, null, cancellationToken);

    public async ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string idempotencyKey,
        string? semanticVersion, string? contractFingerprint, CancellationToken cancellationToken = default)
    {
        var hash = Hash(MutationExecutionRecord.MakeIdentity(tenant, subject, idempotencyKey, semanticVersion, contractFingerprint));
        return Optional(await RunAsync(FindScript, [RecordKey(hash)], [], cancellationToken).ConfigureAwait(false));
    }

    public async ValueTask<MutationExecutionRecord?> FindByRequestIdAsync(string requestId, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(requestId);
        return Optional(await RunAsync(FindByRequestScript, [RequestKey(requestId)], [_prefix], cancellationToken).ConfigureAwait(false));
    }

    public async ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default)
    {
        if (limit <= 0) return Array.Empty<MutationExecutionRecord>();
        var reply = await RunAsync(ListUnresolvedScript, [UnresolvedKey],
            [limit.ToString(CultureInfo.InvariantCulture), _prefix], cancellationToken).ConfigureAwait(false);
        return reply.Where(json => !string.IsNullOrEmpty(json)).Select(Parse).ToList();
    }

    // ---- recovery leases ----

    public async ValueTask<MutationRecoveryLease?> TryAcquireRecoveryLeaseAsync(string requestId, string ownerId,
        TimeSpan duration, CancellationToken cancellationToken = default)
    {
        ValidateDuration(duration);
        var reply = await RunAsync(AcquireScript, [LeaseKey(requestId)], [ownerId, Ms(duration)], cancellationToken).ConfigureAwait(false);
        if (First(reply) != "1" || reply.Count < 3) return null;
        return new MutationRecoveryLease(requestId, ownerId, long.Parse(reply[1], CultureInfo.InvariantCulture),
            DateTimeOffset.FromUnixTimeMilliseconds(long.Parse(reply[2], CultureInfo.InvariantCulture)));
    }

    public async ValueTask<MutationRecoveryLease?> TryRenewRecoveryLeaseAsync(MutationRecoveryLease lease,
        TimeSpan duration, CancellationToken cancellationToken = default)
    {
        ValidateDuration(duration);
        var reply = await RunAsync(RenewScript, [LeaseKey(lease.RequestId)],
            [lease.OwnerId, lease.Epoch.ToString(CultureInfo.InvariantCulture), Ms(duration)], cancellationToken).ConfigureAwait(false);
        if (First(reply) != "1" || reply.Count < 2) return null;
        return lease with { ExpiresAt = DateTimeOffset.FromUnixTimeMilliseconds(long.Parse(reply[1], CultureInfo.InvariantCulture)) };
    }

    public async ValueTask ReleaseRecoveryLeaseAsync(MutationRecoveryLease lease, CancellationToken cancellationToken = default)
        => await RunAsync(ReleaseScript, [LeaseKey(lease.RequestId)],
            [lease.OwnerId, lease.Epoch.ToString(CultureInfo.InvariantCulture)], cancellationToken).ConfigureAwait(false);

    public ValueTask<MutationExecutionRecord?> TryUpdateWithRecoveryLeaseAsync(long expectedVersion,
        MutationExecutionRecord updated, MutationRecoveryLease lease, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(updated);
        ArgumentNullException.ThrowIfNull(lease);
        if (!string.Equals(updated.RequestId, lease.RequestId, StringComparison.Ordinal))
            throw new ArgumentException("The recovery lease must belong to the mutation request being updated.", nameof(lease));
        return UpdateAsync(expectedVersion, updated, lease, cancellationToken);
    }

    // ---- internals ----

    private async ValueTask<MutationExecutionRecord?> UpdateAsync(long expectedVersion, MutationExecutionRecord updated,
        MutationRecoveryLease? lease, CancellationToken cancellationToken)
    {
        var stored = updated.WithVersion(checked(expectedVersion + 1));
        var hash = Hash(updated.Identity);
        string[] args =
        [
            expectedVersion.ToString(CultureInfo.InvariantCulture), stored.Version.ToString(CultureInfo.InvariantCulture),
            stored.RequestId, stored.State.ToWireName(), Millis(stored.StartedAt), Flag(stored.AuditAcknowledged),
            MutationExecutionRecordJson.ToJson(stored), _prefix, hash,
            lease is null ? "0" : "1", lease?.OwnerId ?? "-",
            lease is null ? "0" : lease.Epoch.ToString(CultureInfo.InvariantCulture), lease?.RequestId ?? "-",
        ];
        var reply = await RunAsync(UpdateScript, [RecordKey(hash), UnresolvedKey, LeaseKey(lease?.RequestId ?? "-")], args,
            cancellationToken).ConfigureAwait(false);
        return First(reply) == "1" ? stored : null;
    }

    private async ValueTask<IReadOnlyList<string>> RunAsync(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args,
        CancellationToken cancellationToken)
    {
        try
        {
            var reply = _backend is IAsyncRedisScriptBackend asynchronous
                ? await asynchronous.EvalAsync(script, keys, args, cancellationToken).ConfigureAwait(false)
                : _backend.Eval(script, keys, args);
            return reply ?? throw new MutationLedgerException("The Redis mutation execution ledger returned no reply.");
        }
        catch (MutationLedgerException) { throw; }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("The Redis mutation execution ledger is unavailable.", e); }
    }

    /// <summary>The first element of a reply every script except the list scan must send; anything else is a protocol error.</summary>
    private static string First(IReadOnlyList<string> reply)
        => reply.Count > 0 ? reply[0] : throw new MutationLedgerException("The Redis mutation execution ledger returned an empty reply.");

    private static MutationExecutionRecord? Optional(IReadOnlyList<string> reply)
    {
        var json = First(reply);
        return string.IsNullOrEmpty(json) ? null : Parse(json);
    }

    private static MutationExecutionRecord Parse(string json)
    {
        try { return MutationExecutionRecordJson.FromJson(json); }
        catch (Exception e) when (e is not OperationCanceledException)
        { throw new MutationLedgerException("The Redis mutation execution ledger holds an unreadable record.", e); }
    }

    private static void ValidateDuration(TimeSpan duration)
    {
        if (duration <= TimeSpan.Zero || duration > TimeSpan.FromHours(1))
            throw new ArgumentOutOfRangeException(nameof(duration), "Recovery lease duration must be > 0 and <= 1 hour.");
    }

    private static string Ms(TimeSpan duration) => ((long)Math.Ceiling(duration.TotalMilliseconds)).ToString(CultureInfo.InvariantCulture);
    private static string Millis(DateTimeOffset value) => value.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture);
    private static string Flag(bool value) => value ? "1" : "0";
    private string RecordKey(string hash) => _prefix + "rec:" + hash;
    private string RequestKey(string requestId) => _prefix + "req:" + requestId;
    private string LeaseKey(string requestId) => _prefix + "lease:" + requestId;
    private string UnresolvedKey => _prefix + "unresolved";

    private static string Hash(string value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(value))).ToLowerInvariant();
}
