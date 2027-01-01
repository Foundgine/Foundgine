using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Providers.EventStore.Schema;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Runtime;
using Npgsql;
using Testcontainers.PostgreSql;
using Xunit;

namespace Foundgine.EventStore.Tests;

public sealed class PostgresGatewayExportApprovalStoreIntegrationTests : IAsyncLifetime
{
    private PostgreSqlContainer _postgres = CreateContainer();

    private static PostgreSqlContainer CreateContainer() => new PostgreSqlBuilder()
        .WithImage("postgres:17.11-alpine")
        .WithDatabase("foundgine").WithUsername("foundgine").WithPassword("foundgine")
        .Build();

    private NpgsqlDataSource _dataSource = null!;
    private readonly Codec _codec = new();
    private PostgresFoundgineGatewayExportApprovalStore _store = null!;

    public async Task InitializeAsync()
    {
        (_postgres, _dataSource) = await PostgresReady.StartAsync(_postgres, CreateContainer);
        await EventStoreMigrator.ApplyAsync(_dataSource);
        _store = new PostgresFoundgineGatewayExportApprovalStore(_dataSource, _codec);
    }

    public async Task DisposeAsync()
    {
        await _dataSource.DisposeAsync();
        await _postgres.DisposeAsync();
    }

    [Fact]
    public async Task Record_and_evidence_commit_together_and_another_instance_reads_them()
    {
        var record = Record();
        await _store.CreateAsync(record, Evidence("ExportRequested", record));

        var replica = new PostgresFoundgineGatewayExportApprovalStore(_dataSource, _codec);
        var found = await replica.FindAsync(record.HandleDigest);

        Assert.Equal(record.ExportId, found!.ExportId);
        Assert.Equal(record.RequestedBy, found.RequestedBy);
        Assert.Equal(record.Tenant, found.Tenant);
        Assert.Equal(FoundgineGatewayExportState.Pending, found.State);
        Assert.Equal(record.Plan.PlanFingerprint, found.Plan.PlanFingerprint);
        Assert.Equal(1L, await CountEvidence(record.ExportId));
    }

    [Fact]
    public async Task A_failed_create_leaves_neither_record_nor_evidence()
    {
        var record = Record();
        var evidence = Evidence("ExportRequested", record);
        await _store.AppendEvidenceAsync(evidence);

        await Assert.ThrowsAsync<PostgresException>(async () => await _store.CreateAsync(record, evidence));

        Assert.Null(await _store.FindAsync(record.HandleDigest));
    }

    [Fact]
    public async Task Only_one_of_many_concurrent_consumers_wins()
    {
        var record = Record();
        await _store.CreateAsync(record, Evidence("ExportRequested", record));
        var approved = record with
        {
            State = FoundgineGatewayExportState.Approved, ApprovedBy = "bob",
            ApprovedAt = DateTimeOffset.UtcNow, Version = 1
        };
        Assert.True(await _store.TryUpdateAsync(0, approved, Evidence("ExportApproved", approved)));
        var consumed = approved with { State = FoundgineGatewayExportState.Consumed, Version = 2 };

        var results = await Task.WhenAll(Enumerable.Range(0, 8).Select(_ =>
            Task.Run(async () => await _store.TryUpdateAsync(1, consumed, Evidence("ExportConsumed", consumed)))));

        Assert.Equal(1, results.Count(won => won));
        Assert.Equal(3L, await CountEvidence(record.ExportId));
    }

    [Fact]
    public async Task The_database_clock_refuses_to_approve_an_expired_request()
    {
        var record = Record(DateTimeOffset.UtcNow.AddMinutes(-1));
        await _store.CreateAsync(record, Evidence("ExportRequested", record));
        var approved = record with
        {
            State = FoundgineGatewayExportState.Approved, ApprovedBy = "bob",
            ApprovedAt = DateTimeOffset.UtcNow, Version = 1
        };

        Assert.False(await _store.TryUpdateAsync(0, approved, Evidence("ExportApproved", approved)));
        Assert.Equal(1L, await CountEvidence(record.ExportId));
    }

    [Fact]
    public async Task The_database_refuses_self_approval()
    {
        var record = Record();
        await _store.CreateAsync(record, Evidence("ExportRequested", record));
        var self = record with
        {
            State = FoundgineGatewayExportState.Approved, ApprovedBy = record.RequestedBy,
            ApprovedAt = DateTimeOffset.UtcNow, Version = 1
        };

        await Assert.ThrowsAsync<PostgresException>(
            async () => await _store.TryUpdateAsync(0, self, Evidence("ExportApproved", self)));
    }

    [Fact]
    public async Task Evidence_cannot_be_changed_or_removed_and_survives_a_purge()
    {
        var record = Record(DateTimeOffset.UtcNow.AddMinutes(-1));
        await _store.CreateAsync(record, Evidence("ExportRequested", record));

        foreach (var sql in new[]
                 {
                     "UPDATE foundgine_gateway_export_evidence SET subject = 'x'",
                     "DELETE FROM foundgine_gateway_export_evidence",
                     "TRUNCATE foundgine_gateway_export_evidence"
                 })
        {
            await using var command = _dataSource.CreateCommand(sql);
            await Assert.ThrowsAsync<PostgresException>(() => command.ExecuteNonQueryAsync());
        }

        Assert.True(await _store.PurgeExpiredAsync(DateTimeOffset.UtcNow, 100) >= 1);
        Assert.Null(await _store.FindAsync(record.HandleDigest));
        Assert.Equal(1L, await CountEvidence(record.ExportId));
    }

    private async Task<long> CountEvidence(string exportId)
    {
        await using var command = _dataSource.CreateCommand(
            "SELECT count(*) FROM foundgine_gateway_export_evidence WHERE export_id = @id");
        command.Parameters.AddWithValue("id", exportId);
        return (long)(await command.ExecuteScalarAsync())!;
    }

    private static FoundgineGatewayExportApproval Record(DateTimeOffset? expires = null)
    {
        var plan = new PlanApproval(new SemanticRequest(new EntityId(1), []), Guid.NewGuid().ToString("N"),
            "fingerprint", "model", 1, 1, 1, 1, "alice", DateTimeOffset.UtcNow);
        return new FoundgineGatewayExportApproval(Convert.ToHexString(RandomNumberGenerator.GetBytes(32)),
            Guid.NewGuid().ToString("N"), plan, "alice", "t1", expires ?? DateTimeOffset.UtcNow.AddMinutes(10));
    }

    private static FoundgineGatewayApprovalEvidence Evidence(string type, FoundgineGatewayExportApproval record) =>
        new(Guid.NewGuid().ToString("N"), type, "alice", record.Tenant, record.Plan.PlanFingerprint,
            DateTimeOffset.UtcNow, record.ExpiresAt) { ExportId = record.ExportId, RequestedBy = record.RequestedBy };

    /// <summary>Test double: keeps plans in memory. A real host serializes and encrypts them.</summary>
    private sealed class Codec : IFoundgineGatewayExportPlanCodec
    {
        private readonly System.Collections.Concurrent.ConcurrentDictionary<string, PlanApproval> _plans = new();

        public string EncodePlan(PlanApproval plan)
        {
            var key = Guid.NewGuid().ToString("N");
            _plans[key] = plan;
            return key;
        }

        public PlanApproval DecodePlan(string payload) => _plans[payload];
    }
}
