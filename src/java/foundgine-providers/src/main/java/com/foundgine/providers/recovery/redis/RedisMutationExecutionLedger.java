package com.foundgine.providers.recovery.redis;

import com.foundgine.providers.tools.mcp.redis.RedisScriptBackend;
import com.foundgine.runtime.recovery.IMutationExecutionLedger;
import com.foundgine.runtime.recovery.IMutationRecoveryLeaseStore;
import com.foundgine.runtime.recovery.MutationExecutionRecord;
import com.foundgine.runtime.recovery.MutationExecutionRecordJson;
import com.foundgine.runtime.recovery.MutationLedgerException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Mutation execution ledger and recovery-lease store on a Redis-protocol server (Redis, Valkey). Every operation is one Lua
 * script, so create, version compare-and-set and the lease fence are each atomic on the server, and lease expiry is judged
 * by the server's clock ({@code TIME}), never by a replica's.
 *
 * <p><b>Durability is the deployment's job.</b> This store is only as safe as the Redis deployment under it. A ledger
 * record is the write-ahead intent for a mutation, and a lease epoch is a fencing token; if the server acknowledges a
 * write and then loses it (asynchronous replication followed by a failover, or a restart without append-only persistence
 * with {@code appendfsync always}), a mutation can be executed twice or a stale owner can pass the fence. Run it on a
 * single primary with AOF {@code appendfsync always}, or accept that weaker guarantee knowingly. PostgreSQL remains the
 * recommended ledger where that matters. See {@code docs/REDIS-LEDGER.md}.
 *
 * <p>All keys share the hash tag in the default prefix, so the scripts are valid on a Redis Cluster (everything lands on one
 * slot, which is fine for metadata of this size). A custom prefix must keep its own {@code {tag}} for the same reason.
 * Lease hashes are never deleted, so an epoch cannot restart from 1; remove them yourself once their request is old.
 */
public final class RedisMutationExecutionLedger implements IMutationExecutionLedger, IMutationRecoveryLeaseStore {
    public static final String DEFAULT_KEY_PREFIX = "{foundgine:mutation-ledger}:";

    private static final String CLOCK = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            """;

    private static final String UNRESOLVED = """
            local function unresolved(state, audit)
              return state == 'STARTED' or state == 'IN_DOUBT' or (state == 'COMMITTED' and audit == '0')
            end
            """;

    /** KEYS: record, request index, unresolved set. ARGV: identity hash, request id, state, started ms, audit 0/1, json. */
    static final String CREATE = UNRESOLVED + """
            if redis.call('EXISTS', KEYS[1]) == 1 then
              return {'0', redis.call('HGET', KEYS[1], 'json')}
            end
            redis.call('HSET', KEYS[1], 'version', '1', 'state', ARGV[3], 'started', ARGV[4], 'audit', ARGV[5],
              'request_id', ARGV[2], 'json', ARGV[6])
            redis.call('SET', KEYS[2], ARGV[1])
            if unresolved(ARGV[3], ARGV[5]) then redis.call('ZADD', KEYS[3], ARGV[4], ARGV[1]) end
            return {'1'}
            """;

    /**
     * KEYS: record, unresolved set, lease. ARGV: expected version, next version, request id, state, started ms, audit 0/1,
     * json, key prefix, identity hash, fenced 0/1, lease owner, lease epoch, lease request id.
     */
    static final String UPDATE = CLOCK + UNRESOLVED + """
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

    /** KEYS: record. */
    static final String FIND = """
            return {redis.call('HGET', KEYS[1], 'json') or ''}
            """;

    /** KEYS: request index. ARGV: key prefix. */
    static final String FIND_BY_REQUEST = """
            local id = redis.call('GET', KEYS[1])
            if not id then return {''} end
            return {redis.call('HGET', ARGV[1] .. 'rec:' .. id, 'json') or ''}
            """;

    /** KEYS: unresolved set. ARGV: limit, key prefix. */
    static final String LIST_UNRESOLVED = """
            local out = {}
            for _, id in ipairs(redis.call('ZRANGE', KEYS[1], 0, tonumber(ARGV[1]) - 1)) do
              local json = redis.call('HGET', ARGV[2] .. 'rec:' .. id, 'json')
              if json then out[#out + 1] = json end
            end
            return out
            """;

    /** KEYS: lease. ARGV: owner, duration ms. Reply: {'1', epoch, expires ms} or {'0'}. */
    static final String ACQUIRE = CLOCK + """
            local expires = redis.call('HGET', KEYS[1], 'expires')
            if expires and tonumber(expires) > now then return {'0'} end
            local epoch = redis.call('HINCRBY', KEYS[1], 'epoch', 1)
            local until_ms = now + tonumber(ARGV[2])
            redis.call('HSET', KEYS[1], 'owner', ARGV[1], 'expires', string.format('%.0f', until_ms))
            return {'1', tostring(epoch), string.format('%.0f', until_ms)}
            """;

    /** KEYS: lease. ARGV: owner, epoch, duration ms. */
    static final String RENEW = CLOCK + """
            local lease = redis.call('HMGET', KEYS[1], 'owner', 'epoch', 'expires')
            if not lease[1] or lease[1] ~= ARGV[1] or lease[2] ~= ARGV[2] or tonumber(lease[3]) <= now then
              return {'0'}
            end
            local until_ms = now + tonumber(ARGV[3])
            redis.call('HSET', KEYS[1], 'expires', string.format('%.0f', until_ms))
            return {'1', string.format('%.0f', until_ms)}
            """;

    /** KEYS: lease. ARGV: owner, epoch. */
    static final String RELEASE = CLOCK + """
            local lease = redis.call('HMGET', KEYS[1], 'owner', 'epoch')
            if lease[1] == ARGV[1] and lease[2] == ARGV[2] then
              redis.call('HSET', KEYS[1], 'expires', string.format('%.0f', now))
            end
            return {'1'}
            """;

    private final RedisScriptBackend backend;
    private final String prefix;

    public RedisMutationExecutionLedger(RedisScriptBackend backend) {
        this(backend, DEFAULT_KEY_PREFIX);
    }

    public RedisMutationExecutionLedger(RedisScriptBackend backend, String keyPrefix) {
        this.backend = Objects.requireNonNull(backend, "backend");
        if (keyPrefix == null || keyPrefix.isBlank() || !keyPrefix.matches("\\S+"))
            throw new IllegalArgumentException("keyPrefix must be non-empty and contain no whitespace.");
        this.prefix = keyPrefix;
    }

    // ---- ledger ----

    @Override public CreateResult tryCreate(MutationExecutionRecord record) {
        Objects.requireNonNull(record, "record");
        MutationExecutionRecord stored = record.withVersion(1);
        String hash = hash(record.identity());
        List<String> reply = run(CREATE, List.of(recordKey(hash), requestKey(stored.requestId()), unresolvedKey()),
                List.of(hash, stored.requestId(), stored.state().name(), millis(stored.startedAt()),
                        flag(stored.auditAcknowledged()), MutationExecutionRecordJson.toJson(stored)));
        if ("1".equals(first(reply))) return new CreateResult(true, stored);
        String json = reply.size() > 1 ? reply.get(1) : "";
        if (json == null || json.isEmpty())
            throw new MutationLedgerException("The conflicting mutation ledger identity disappeared.");
        return new CreateResult(false, parse(json));
    }

    @Override public Optional<MutationExecutionRecord> tryUpdate(long expectedVersion, MutationExecutionRecord updated) {
        Objects.requireNonNull(updated, "updated");
        return update(expectedVersion, updated, null);
    }

    @Override public Optional<MutationExecutionRecord> find(String tenant, String subject, String idempotencyKey) {
        return find(tenant, subject, idempotencyKey, null, null);
    }

    @Override public Optional<MutationExecutionRecord> find(String tenant, String subject, String idempotencyKey,
            String semanticVersion, String contractFingerprint) {
        String hash = hash(MutationExecutionRecord.identity(
                tenant, subject, idempotencyKey, semanticVersion, contractFingerprint));
        return optional(run(FIND, List.of(recordKey(hash)), List.of()));
    }

    @Override public Optional<MutationExecutionRecord> findByRequestId(String requestId) {
        Objects.requireNonNull(requestId, "requestId");
        return optional(run(FIND_BY_REQUEST, List.of(requestKey(requestId)), List.of(prefix)));
    }

    @Override public List<MutationExecutionRecord> listUnresolved(int limit) {
        if (limit <= 0) return List.of();
        List<MutationExecutionRecord> result = new ArrayList<>();
        for (String json : run(LIST_UNRESOLVED, List.of(unresolvedKey()), List.of(Integer.toString(limit), prefix)))
            if (json != null && !json.isEmpty()) result.add(parse(json));
        return List.copyOf(result);
    }

    // ---- recovery leases ----

    @Override public Optional<RecoveryLease> tryAcquireRecoveryLease(String requestId, String ownerId, Duration duration) {
        validate(duration);
        List<String> reply = run(ACQUIRE, List.of(leaseKey(requestId)), List.of(ownerId, Long.toString(duration.toMillis())));
        if (!"1".equals(first(reply)) || reply.size() < 3) return Optional.empty();
        return Optional.of(new RecoveryLease(requestId, ownerId, Long.parseLong(reply.get(1)),
                Instant.ofEpochMilli(Long.parseLong(reply.get(2)))));
    }

    @Override public Optional<RecoveryLease> tryRenewRecoveryLease(RecoveryLease lease, Duration duration) {
        validate(duration);
        List<String> reply = run(RENEW, List.of(leaseKey(lease.requestId())),
                List.of(lease.ownerId(), Long.toString(lease.epoch()), Long.toString(duration.toMillis())));
        if (!"1".equals(first(reply)) || reply.size() < 2) return Optional.empty();
        return Optional.of(new RecoveryLease(lease.requestId(), lease.ownerId(), lease.epoch(),
                Instant.ofEpochMilli(Long.parseLong(reply.get(1)))));
    }

    @Override public void releaseRecoveryLease(RecoveryLease lease) {
        run(RELEASE, List.of(leaseKey(lease.requestId())), List.of(lease.ownerId(), Long.toString(lease.epoch())));
    }

    @Override public Optional<MutationExecutionRecord> tryUpdateWithRecoveryLease(long expectedVersion,
            MutationExecutionRecord updated, RecoveryLease lease) {
        Objects.requireNonNull(updated, "updated");
        Objects.requireNonNull(lease, "lease");
        if (!updated.requestId().equals(lease.requestId()))
            throw new IllegalArgumentException("The recovery lease must belong to the mutation request being updated.");
        return update(expectedVersion, updated, lease);
    }

    // ---- internals ----

    private Optional<MutationExecutionRecord> update(long expectedVersion, MutationExecutionRecord updated, RecoveryLease lease) {
        MutationExecutionRecord stored = updated.withVersion(Math.addExact(expectedVersion, 1));
        String hash = hash(updated.identity());
        List<String> args = List.of(Long.toString(expectedVersion), Long.toString(stored.version()), stored.requestId(),
                stored.state().name(), millis(stored.startedAt()), flag(stored.auditAcknowledged()),
                MutationExecutionRecordJson.toJson(stored), prefix, hash,
                lease == null ? "0" : "1", lease == null ? "-" : lease.ownerId(),
                lease == null ? "0" : Long.toString(lease.epoch()), lease == null ? "-" : lease.requestId());
        List<String> reply = run(UPDATE,
                List.of(recordKey(hash), unresolvedKey(), leaseKey(lease == null ? "-" : lease.requestId())), args);
        return "1".equals(first(reply)) ? Optional.of(stored) : Optional.empty();
    }

    private List<String> run(String script, List<String> keys, List<String> args) {
        try {
            List<String> reply = backend.eval(script, keys, args);
            if (reply == null) throw new MutationLedgerException("The Redis mutation execution ledger returned no reply.");
            return reply;
        } catch (MutationLedgerException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MutationLedgerException("The Redis mutation execution ledger is unavailable.", e);
        }
    }

    /** The first element of a reply every script except the list scan must send; anything else is a protocol error. */
    private static String first(List<String> reply) {
        if (reply.isEmpty()) throw new MutationLedgerException("The Redis mutation execution ledger returned an empty reply.");
        return reply.get(0);
    }

    private static Optional<MutationExecutionRecord> optional(List<String> reply) {
        String json = first(reply);
        return json == null || json.isEmpty() ? Optional.empty() : Optional.of(parse(json));
    }

    private static MutationExecutionRecord parse(String json) {
        try {
            return MutationExecutionRecordJson.fromJson(json);
        } catch (RuntimeException e) {
            throw new MutationLedgerException("The Redis mutation execution ledger holds an unreadable record.", e);
        }
    }

    private static void validate(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative() || duration.compareTo(Duration.ofHours(1)) > 0)
            throw new IllegalArgumentException("Recovery lease duration must be > 0 and <= 1 hour.");
    }

    private static String millis(Instant value) { return Long.toString(value.toEpochMilli()); }
    private static String flag(boolean value) { return value ? "1" : "0"; }
    private String recordKey(String hash) { return prefix + "rec:" + hash; }
    private String requestKey(String requestId) { return prefix + "req:" + requestId; }
    private String leaseKey(String requestId) { return prefix + "lease:" + requestId; }
    private String unresolvedKey() { return prefix + "unresolved"; }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("SHA-256 is unavailable.", e); }
    }
}
