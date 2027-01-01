using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime;
using Npgsql;
using NpgsqlTypes;

namespace Foundgine.Providers.Gateway.Approvals;

/// <summary>
/// Application-supplied, AOT-safe serialization of an export plan. The plan carries no security context.
/// Encrypt it at rest, for example with <see cref="EncryptingFoundgineGatewayExportPlanCodec"/>.
/// </summary>
public interface IFoundgineGatewayExportPlanCodec
{
    string EncodePlan(PlanApproval plan);
    PlanApproval DecodePlan(string payload);
}

/// <summary>AES-256-GCM encryption of export plans around a host codec, with rotatable key ids.</summary>
public sealed class EncryptingFoundgineGatewayExportPlanCodec(
    IFoundgineGatewayExportPlanCodec inner, IFoundgineGatewayApprovalKeyProvider keys) : IFoundgineGatewayExportPlanCodec
{
    private readonly IFoundgineGatewayExportPlanCodec _inner = inner ?? throw new ArgumentNullException(nameof(inner));
    private readonly IFoundgineGatewayApprovalKeyProvider _keys = keys ?? throw new ArgumentNullException(nameof(keys));

    public string EncodePlan(PlanApproval plan)
    {
        var keyId = _keys.CurrentKeyId;
        ApprovalPayloadEnvelope.RequireKeyId(keyId);
        return ApprovalPayloadEnvelope.Seal(_inner.EncodePlan(plan), keyId, _keys.GetKey(keyId));
    }

    public PlanApproval DecodePlan(string payload) => _inner.DecodePlan(ApprovalPayloadEnvelope.Open(payload, _keys));
}

/// <summary>
/// Durable export approval store, shared between replicas. Each state change commits with its evidence in one
/// transaction. Apply the schema with <c>EventStoreMigrator</c>.
/// </summary>
public sealed class PostgresFoundgineGatewayExportApprovalStore : IFoundgineGatewayExportApprovalStore
{
    private readonly NpgsqlDataSource _dataSource;
    private readonly IFoundgineGatewayExportPlanCodec _codec;
    private readonly bool _enforceDatabaseClock;

    /// <param name="codec"></param>
    /// <param name="enforceDatabaseClock">
    /// When true (default), approving and consuming also require the request to be unexpired by the database clock.
    /// Disable only in tests that drive time with a fixed clock.
    /// </param>
    /// <param name="dataSource"></param>
    public PostgresFoundgineGatewayExportApprovalStore(NpgsqlDataSource dataSource,
        IFoundgineGatewayExportPlanCodec codec, bool enforceDatabaseClock = true)
    {
        _dataSource = dataSource ?? throw new ArgumentNullException(nameof(dataSource));
        _codec = codec ?? throw new ArgumentNullException(nameof(codec));
        _enforceDatabaseClock = enforceDatabaseClock;
    }

    public async ValueTask CreateAsync(FoundgineGatewayExportApproval approval,
        FoundgineGatewayApprovalEvidence evidence, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(approval);
        ArgumentNullException.ThrowIfNull(evidence);
        var payload = _codec.EncodePlan(approval.Plan);
        await using var c = await _dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        await using var tx = await c.BeginTransactionAsync(cancellationToken).ConfigureAwait(false);
        await using (var insert = new NpgsqlCommand("""
            INSERT INTO foundgine_gateway_export_approvals(handle_digest, export_id, state, version, requested_by,
                tenant_id, approved_by, approved_at, expires_at, plan_fingerprint, plan_payload)
            VALUES (@digest, @export, @state, @version, @requested, @tenant, @approver, @approved, @expires,
                @fingerprint, @payload)
            """, c, tx))
        {
            insert.Parameters.AddWithValue("digest", approval.HandleDigest);
            insert.Parameters.AddWithValue("export", approval.ExportId);
            insert.Parameters.AddWithValue("requested", approval.RequestedBy);
            Text(insert, "tenant", approval.Tenant);
            BindState(insert, approval);
            insert.Parameters.AddWithValue("expires", approval.ExpiresAt.ToUniversalTime());
            insert.Parameters.AddWithValue("fingerprint", Hash(approval.Plan.PlanFingerprint));
            insert.Parameters.AddWithValue("payload", payload);
            await insert.ExecuteNonQueryAsync(cancellationToken).ConfigureAwait(false);
        }
        await InsertEvidenceAsync(c, tx, evidence, cancellationToken).ConfigureAwait(false);
        await tx.CommitAsync(cancellationToken).ConfigureAwait(false);
    }

    public async ValueTask<FoundgineGatewayExportApproval?> FindAsync(string handleDigest,
        CancellationToken cancellationToken = default)
    {
        await using var c = await _dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        await using var select = new NpgsqlCommand("""
            SELECT export_id, state, version, requested_by, tenant_id, approved_by, approved_at, expires_at,
                plan_fingerprint, plan_payload
            FROM foundgine_gateway_export_approvals WHERE handle_digest = @digest
            """, c);
        select.Parameters.AddWithValue("digest", handleDigest);
        await using var row = await select.ExecuteReaderAsync(cancellationToken).ConfigureAwait(false);
        if (!await row.ReadAsync(cancellationToken).ConfigureAwait(false)) return null;

        var plan = _codec.DecodePlan(row.GetString(9));
        if (!string.Equals(Hash(plan.PlanFingerprint), row.GetString(8), StringComparison.Ordinal))
            throw new InvalidOperationException("The stored export plan does not match its recorded fingerprint.");
        return new FoundgineGatewayExportApproval(handleDigest, row.GetString(0), plan, row.GetString(3),
            row.IsDBNull(4) ? null : row.GetString(4), row.GetFieldValue<DateTimeOffset>(7),
            Enum.Parse<FoundgineGatewayExportState>(row.GetString(1)),
            row.IsDBNull(5) ? null : row.GetString(5),
            row.IsDBNull(6) ? null : row.GetFieldValue<DateTimeOffset>(6), row.GetInt64(2));
    }

    public async ValueTask<bool> TryUpdateAsync(long expectedVersion, FoundgineGatewayExportApproval next,
        FoundgineGatewayApprovalEvidence evidence, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(next);
        ArgumentNullException.ThrowIfNull(evidence);
        var live = _enforceDatabaseClock &&
                   next.State is FoundgineGatewayExportState.Approved or FoundgineGatewayExportState.Consumed;
        await using var c = await _dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        await using var tx = await c.BeginTransactionAsync(cancellationToken).ConfigureAwait(false);
        await using (var update = new NpgsqlCommand(
            "UPDATE foundgine_gateway_export_approvals SET state = @state, version = @version, " +
            "approved_by = @approver, approved_at = @approved WHERE handle_digest = @digest AND version = @expected" +
            (live ? " AND expires_at > clock_timestamp()" : ""), c, tx))
        {
            update.Parameters.AddWithValue("digest", next.HandleDigest);
            update.Parameters.AddWithValue("expected", expectedVersion);
            BindState(update, next);
            if (await update.ExecuteNonQueryAsync(cancellationToken).ConfigureAwait(false) != 1)
                return false; // disposing the transaction rolls it back
        }
        await InsertEvidenceAsync(c, tx, evidence, cancellationToken).ConfigureAwait(false);
        await tx.CommitAsync(cancellationToken).ConfigureAwait(false);
        return true;
    }

    public async ValueTask AppendEvidenceAsync(FoundgineGatewayApprovalEvidence evidence,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(evidence);
        await using var c = await _dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        await InsertEvidenceAsync(c, null, evidence, cancellationToken).ConfigureAwait(false);
    }

    /// <summary>
    /// Deletes requests that have expired, whatever their state; evidence is kept. Removes at most
    /// <paramref name="batchSize"/> rows per call.
    /// </summary>
    public async ValueTask<int> PurgeExpiredAsync(DateTimeOffset now, int batchSize,
        CancellationToken cancellationToken = default)
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(batchSize, 1);
        await using var c = await _dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        await using var delete = new NpgsqlCommand("""
            DELETE FROM foundgine_gateway_export_approvals WHERE handle_digest IN (
                SELECT handle_digest FROM foundgine_gateway_export_approvals
                WHERE expires_at <= @now ORDER BY expires_at LIMIT @limit FOR UPDATE SKIP LOCKED)
            """, c);
        delete.Parameters.AddWithValue("now", now.ToUniversalTime());
        delete.Parameters.AddWithValue("limit", batchSize);
        return await delete.ExecuteNonQueryAsync(cancellationToken).ConfigureAwait(false);
    }

    // A plan fingerprint is the whole plan as text, filter and row-rule values included, so it has no length bound
    // and may be sensitive. Only its SHA-256 goes into these unencrypted columns.
    private static string Hash(string fingerprint) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(fingerprint)));

    private static void BindState(NpgsqlCommand command, FoundgineGatewayExportApproval approval)
    {
        command.Parameters.AddWithValue("state", approval.State.ToString());
        command.Parameters.AddWithValue("version", approval.Version);
        Text(command, "approver", approval.ApprovedBy);
        command.Parameters.Add("approved", NpgsqlDbType.TimestampTz).Value =
            (object?)approval.ApprovedAt?.ToUniversalTime() ?? DBNull.Value;
    }

    private static void Text(NpgsqlCommand command, string name, string? value) =>
        command.Parameters.Add(name, NpgsqlDbType.Varchar).Value = (object?)value ?? DBNull.Value;

    private static async ValueTask InsertEvidenceAsync(NpgsqlConnection connection, NpgsqlTransaction? transaction,
        FoundgineGatewayApprovalEvidence evidence, CancellationToken cancellationToken)
    {
        await using var insert = new NpgsqlCommand("""
            INSERT INTO foundgine_gateway_export_evidence(event_id, export_id, event_type, subject, requested_by,
                tenant_id, plan_fingerprint, occurred_at, expires_at)
            VALUES (@id, @export, @type, @subject, @requested, @tenant, @fingerprint, @occurred, @expires)
            """, connection, transaction);
        insert.Parameters.AddWithValue("id", evidence.EventId);
        Text(insert, "export", evidence.ExportId);
        insert.Parameters.AddWithValue("type", evidence.EventType);
        insert.Parameters.AddWithValue("subject", evidence.Subject);
        Text(insert, "requested", evidence.RequestedBy);
        Text(insert, "tenant", evidence.Tenant);
        insert.Parameters.AddWithValue("fingerprint", Hash(evidence.PlanFingerprint));
        insert.Parameters.AddWithValue("occurred", evidence.OccurredAt.ToUniversalTime());
        insert.Parameters.AddWithValue("expires", evidence.ExpiresAt.ToUniversalTime());
        await insert.ExecuteNonQueryAsync(cancellationToken).ConfigureAwait(false);
    }
}
