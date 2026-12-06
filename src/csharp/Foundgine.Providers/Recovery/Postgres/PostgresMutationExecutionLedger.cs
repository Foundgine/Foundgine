using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime.Recovery;
using Npgsql;

namespace Foundgine.Providers.Recovery.Postgres;

/// <summary>
/// Cluster-shared mutation ledger. PostgreSQL uniqueness and compare-and-set updates coordinate concurrent replicas;
/// records are committed before the engine dispatches provider work. Database errors fail closed.
/// </summary>
public sealed class PostgresMutationExecutionLedger(NpgsqlDataSource dataSource) : IMutationExecutionLedger, IMutationRecoveryLeaseStore
{
    private readonly NpgsqlDataSource _dataSource = dataSource ?? throw new ArgumentNullException(nameof(dataSource));


    public async ValueTask<MutationRecoveryLease?> TryAcquireRecoveryLeaseAsync(string requestId, string ownerId,
        TimeSpan duration, CancellationToken cancellationToken = default)
    {
        if (duration <= TimeSpan.Zero || duration > TimeSpan.FromHours(1)) throw new ArgumentOutOfRangeException(nameof(duration));
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("""
                INSERT INTO foundgine_mutation_recovery_lease(request_id,owner_id,lease_epoch,expires_at)
                VALUES(@request,@owner,1,clock_timestamp() + @duration)
                ON CONFLICT(request_id) DO UPDATE SET owner_id=EXCLUDED.owner_id,
                    lease_epoch=foundgine_mutation_recovery_lease.lease_epoch+1,
                    expires_at=clock_timestamp() + @duration
                WHERE foundgine_mutation_recovery_lease.expires_at <= clock_timestamp()
                RETURNING lease_epoch, expires_at
                """, c);
            cmd.Parameters.AddWithValue("request", requestId); cmd.Parameters.AddWithValue("owner", ownerId);
            cmd.Parameters.AddWithValue("duration", duration);
            await using var r = await cmd.ExecuteReaderAsync(cancellationToken);
            return await r.ReadAsync(cancellationToken)
                ? new MutationRecoveryLease(requestId, ownerId, r.GetInt64(0), r.GetFieldValue<DateTimeOffset>(1)) : null;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("Could not acquire distributed mutation recovery ownership.", e); }
    }

    public async ValueTask<MutationRecoveryLease?> TryRenewRecoveryLeaseAsync(MutationRecoveryLease lease,
        TimeSpan duration, CancellationToken cancellationToken = default)
    {
        if (duration <= TimeSpan.Zero || duration > TimeSpan.FromHours(1)) throw new ArgumentOutOfRangeException(nameof(duration));
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("""
                UPDATE foundgine_mutation_recovery_lease SET expires_at=clock_timestamp() + @duration
                WHERE request_id=@request AND owner_id=@owner AND lease_epoch=@epoch AND expires_at > clock_timestamp()
                RETURNING expires_at
                """, c);
            cmd.Parameters.AddWithValue("duration", duration); cmd.Parameters.AddWithValue("request", lease.RequestId);
            cmd.Parameters.AddWithValue("owner", lease.OwnerId); cmd.Parameters.AddWithValue("epoch", lease.Epoch);
            var value = await cmd.ExecuteScalarAsync(cancellationToken);
            return value is DateTimeOffset expires ? lease with { ExpiresAt = expires } : null;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("Could not renew distributed mutation recovery ownership.", e); }
    }

    public async ValueTask ReleaseRecoveryLeaseAsync(MutationRecoveryLease lease, CancellationToken cancellationToken = default)
    {
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("UPDATE foundgine_mutation_recovery_lease SET expires_at=clock_timestamp() WHERE request_id=@request AND owner_id=@owner AND lease_epoch=@epoch", c);
            cmd.Parameters.AddWithValue("request", lease.RequestId); cmd.Parameters.AddWithValue("owner", lease.OwnerId);
            cmd.Parameters.AddWithValue("epoch", lease.Epoch); await cmd.ExecuteNonQueryAsync(cancellationToken);
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("Could not release distributed mutation recovery ownership.", e); }
    }

    public async ValueTask<MutationExecutionRecord?> TryUpdateWithRecoveryLeaseAsync(long expectedVersion,
        MutationExecutionRecord updated, MutationRecoveryLease lease, CancellationToken cancellationToken = default)
    {
        if (!string.Equals(updated.RequestId, lease.RequestId, StringComparison.Ordinal))
            throw new ArgumentException("The recovery lease must belong to the mutation request being updated.", nameof(lease));
        try
        {
            var stored = updated.WithVersion(checked(expectedVersion + 1));
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("""
                UPDATE foundgine_mutation_execution_ledger l SET request_id=@request,record_version=@next,state=@state,
                    started_at=@started,audit_acknowledged=@audit,record_json=@json
                FROM foundgine_mutation_recovery_lease r
                WHERE l.identity_key=@identity AND l.record_version=@expected AND l.request_id=@leaseRequest
                  AND r.request_id=l.request_id AND r.owner_id=@owner AND r.lease_epoch=@epoch
                  AND r.expires_at > clock_timestamp()
                """, c);
            Bind(cmd, updated, stored); cmd.Parameters.AddWithValue("expected", expectedVersion);
            cmd.Parameters.AddWithValue("next", stored.Version); cmd.Parameters.AddWithValue("leaseRequest", lease.RequestId);
            cmd.Parameters.AddWithValue("owner", lease.OwnerId); cmd.Parameters.AddWithValue("epoch", lease.Epoch);
            return await cmd.ExecuteNonQueryAsync(cancellationToken) == 1 ? stored : null;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("Fenced mutation recovery update failed.", e); }
    }

    public async ValueTask<MutationLedgerCreateResult> TryCreateAsync(MutationExecutionRecord record, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(record);
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            var stored = record.WithVersion(1);
            await using (var insert = new NpgsqlCommand("""
                INSERT INTO foundgine_mutation_execution_ledger(identity_key,request_id,record_version,state,started_at,audit_acknowledged,record_json)
                VALUES(@identity,@request,1,@state,@started,@audit,@json) ON CONFLICT(identity_key) DO NOTHING
                """, c))
            {
                Bind(insert, record, stored);
                if (await insert.ExecuteNonQueryAsync(cancellationToken) == 1)
                    return new MutationLedgerCreateResult(true, stored);
            }
            return new MutationLedgerCreateResult(false, await FindByIdentity(c, record.Identity, cancellationToken)
                ?? throw new MutationLedgerException("The conflicting mutation ledger identity disappeared."));
        }
        catch (MutationLedgerException) { throw; }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e); }
    }

    public async ValueTask<MutationExecutionRecord?> TryUpdateAsync(long expectedVersion, MutationExecutionRecord updated, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(updated);
        try
        {
            var stored = updated.WithVersion(checked(expectedVersion + 1));
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var command = new NpgsqlCommand("""
                UPDATE foundgine_mutation_execution_ledger SET request_id=@request,record_version=@next,state=@state,
                    started_at=@started,audit_acknowledged=@audit,record_json=@json
                WHERE identity_key=@identity AND record_version=@expected
                """, c);
            Bind(command, updated, stored);
            command.Parameters.AddWithValue("expected", expectedVersion);
            command.Parameters.AddWithValue("next", stored.Version);
            return await command.ExecuteNonQueryAsync(cancellationToken) == 1 ? stored : null;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) when (e is not MutationLedgerException)
        { throw new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e); }
    }

    public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string idempotencyKey, CancellationToken cancellationToken = default)
        => FindAsync(tenant, subject, idempotencyKey, null, null, cancellationToken);

    public async ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string idempotencyKey,
        string? semanticVersion, string? contractFingerprint, CancellationToken cancellationToken = default)
    {
        var identity = MutationExecutionRecord.MakeIdentity(tenant, subject, idempotencyKey, semanticVersion, contractFingerprint);
        return await FindByIdentitySafe(identity, cancellationToken);
    }

    public async ValueTask<MutationExecutionRecord?> FindByRequestIdAsync(string requestId, CancellationToken cancellationToken = default)
    {
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("SELECT record_json FROM foundgine_mutation_execution_ledger WHERE request_id=@request", c);
            cmd.Parameters.AddWithValue("request", requestId);
            var value = await cmd.ExecuteScalarAsync(cancellationToken);
            return value is string json ? MutationExecutionRecordJson.FromJson(json) : null;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e); }
    }

    public async ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default)
    {
        if (limit <= 0) return Array.Empty<MutationExecutionRecord>();
        try
        {
            await using var c = await _dataSource.OpenConnectionAsync(cancellationToken);
            await using var cmd = new NpgsqlCommand("""
                SELECT record_json FROM foundgine_mutation_execution_ledger
                WHERE state IN ('STARTED','IN_DOUBT') OR (state='COMMITTED' AND audit_acknowledged=FALSE)
                ORDER BY started_at LIMIT @limit
                """, c);
            cmd.Parameters.AddWithValue("limit", limit);
            var result = new List<MutationExecutionRecord>();
            await using var reader = await cmd.ExecuteReaderAsync(cancellationToken);
            while (await reader.ReadAsync(cancellationToken)) result.Add(MutationExecutionRecordJson.FromJson(reader.GetString(0)));
            return result;
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e); }
    }

    private async ValueTask<MutationExecutionRecord?> FindByIdentitySafe(string identity, CancellationToken token)
    {
        try { await using var c = await _dataSource.OpenConnectionAsync(token); return await FindByIdentity(c, identity, token); }
        catch (OperationCanceledException) { throw; }
        catch (Exception e) { throw new MutationLedgerException("The PostgreSQL mutation execution ledger is unavailable.", e); }
    }

    private static async ValueTask<MutationExecutionRecord?> FindByIdentity(NpgsqlConnection c, string identity, CancellationToken token)
    {
        await using var cmd = new NpgsqlCommand("SELECT record_json FROM foundgine_mutation_execution_ledger WHERE identity_key=@identity", c);
        cmd.Parameters.AddWithValue("identity", Hash(identity));
        var value = await cmd.ExecuteScalarAsync(token);
        return value is string json ? MutationExecutionRecordJson.FromJson(json) : null;
    }

    private static void Bind(NpgsqlCommand cmd, MutationExecutionRecord identityRecord, MutationExecutionRecord stored)
    {
        cmd.Parameters.AddWithValue("identity", Hash(identityRecord.Identity));
        cmd.Parameters.AddWithValue("request", stored.RequestId);
        cmd.Parameters.AddWithValue("state", stored.State.ToWireName());
        cmd.Parameters.AddWithValue("started", stored.StartedAt);
        cmd.Parameters.AddWithValue("audit", stored.AuditAcknowledged);
        cmd.Parameters.AddWithValue("json", MutationExecutionRecordJson.ToJson(stored));
    }

    private static string Hash(string value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(value))).ToLowerInvariant();
}
