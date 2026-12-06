using Foundgine.Providers.Recovery.Postgres;
using Foundgine.Runtime.Recovery;
using Npgsql;
using Xunit;
using Testcontainers.PostgreSql;

namespace Foundgine.EventStore.Tests;

/// <summary>Real PostgreSQL cross-instance tests for the distributed mutation execution ledger.</summary>
public sealed class PostgresMutationExecutionLedgerIntegrationTests : IAsyncLifetime
{
    private PostgreSqlContainer _postgres = new PostgreSqlBuilder()
        .WithImage("postgres:17.11-alpine").WithDatabase("foundgine").WithUsername("foundgine").WithPassword("foundgine").Build();
    private NpgsqlDataSource _dataSource = null!;

    public async Task InitializeAsync()
    {
        (_postgres, _dataSource) = await PostgresReady.StartAsync(_postgres, () => new PostgreSqlBuilder()
            .WithImage("postgres:17.11-alpine").WithDatabase("foundgine").WithUsername("foundgine").WithPassword("foundgine").Build());
        PostgresMutationExecutionLedgerMigrator.Apply(_dataSource);
    }

    public async Task DisposeAsync()
    {
        await _dataSource.DisposeAsync();
        await _postgres.DisposeAsync();
    }

    [Fact]
    public async Task CreateCompareAndSetAndUnresolvedSweepCoordinateAcrossInstances()
    {
        var a = new PostgresMutationExecutionLedger(_dataSource);
        var b = new PostgresMutationExecutionLedger(_dataSource);
        var fixture = FindRepoFile("src/conformance/mutation-ledger-journal.jsonl");
        var seed = MutationExecutionRecordJson.FromJson((await File.ReadAllLinesAsync(fixture))[0]);
        // Isolate this test's identity from other parallel test runs.
        seed = new MutationExecutionRecord(seed.Tenant, seed.Subject, "pg-ledger-" + Guid.NewGuid().ToString("N"),
            "req-" + Guid.NewGuid().ToString("N"), seed.PlanFingerprint, seed.CorrelationId, seed.State, seed.Attempt, 0,
            seed.StartedAt, seed.UpdatedAt, seed.LeaseExpiresAt, seed.Receipt, seed.AffectedRows,
            seed.AuditAcknowledged, seed.Resolution);

        var created = await a.TryCreateAsync(seed);
        Assert.True(created.Created);
        Assert.Equal(1, created.Record.Version);
        var duplicate = await b.TryCreateAsync(seed);
        Assert.False(duplicate.Created);
        Assert.Equal(created.Record.RequestId, duplicate.Record.RequestId);
        Assert.Contains(await b.ListUnresolvedAsync(100), r => r.RequestId == seed.RequestId);

        var doubt = created.Record.Transition(MutationExecutionState.InDoubt, DateTimeOffset.UtcNow,
            created.Record.Receipt, created.Record.AffectedRows, "test: provider outcome unknown");
        Assert.NotNull(await b.TryUpdateAsync(1, doubt));
        Assert.Null(await a.TryUpdateAsync(1, doubt));
        Assert.Equal(2, (await a.FindAsync(seed.Tenant, seed.Subject, seed.IdempotencyKey))!.Version);
        Assert.NotNull(await a.FindByRequestIdAsync(seed.RequestId));
        Assert.Contains(await a.ListUnresolvedAsync(100), r => r.RequestId == seed.RequestId && r.State == MutationExecutionState.InDoubt);
    }

    [Fact]
    public async Task SameIdempotencyKeyIsIndependentAcrossSemanticVersionsAndContractFingerprints()
    {
        var ledger = new PostgresMutationExecutionLedger(_dataSource);
        var fixture = FindRepoFile("src/conformance/mutation-ledger-journal.jsonl");
        var seed = MutationExecutionRecordJson.FromJson((await File.ReadAllLinesAsync(fixture))[0]);
        var scopeKey = "pg-version-scope-" + Guid.NewGuid().ToString("N");
        MutationExecutionRecord Scoped(string version, string fingerprint) => new(
            seed.Tenant, seed.Subject, scopeKey, "req-" + Guid.NewGuid().ToString("N"), seed.PlanFingerprint,
            seed.CorrelationId, seed.State, seed.Attempt, 0, seed.StartedAt, seed.UpdatedAt, seed.LeaseExpiresAt,
            seed.Receipt, seed.AffectedRows, seed.AuditAcknowledged, seed.Resolution, version, fingerprint);

        var v1a = Scoped("v1", "contract-a");
        var v1b = Scoped("v1", "contract-b");
        var v2 = Scoped("v2", "contract-b");
        Assert.True((await ledger.TryCreateAsync(v1a)).Created);
        Assert.True((await ledger.TryCreateAsync(v1b)).Created);
        Assert.True((await ledger.TryCreateAsync(v2)).Created);
        Assert.Equal(v1a.RequestId, (await ledger.FindAsync(seed.Tenant, seed.Subject, scopeKey, "v1", "contract-a"))!.RequestId);
        Assert.Equal(v1b.RequestId, (await ledger.FindAsync(seed.Tenant, seed.Subject, scopeKey, "v1", "contract-b"))!.RequestId);
        Assert.Equal(v2.RequestId, (await ledger.FindAsync(seed.Tenant, seed.Subject, scopeKey, "v2", "contract-b"))!.RequestId);
        Assert.Null(await ledger.FindAsync(seed.Tenant, seed.Subject, scopeKey));
    }

    [Fact]
    public async Task RecoveryLeaseIsExclusiveAndFencesAnExpiredOrSupersededWorker()
    {
        var a = new PostgresMutationExecutionLedger(_dataSource);
        var b = new PostgresMutationExecutionLedger(_dataSource);
        var fixture = FindRepoFile("src/conformance/mutation-ledger-journal.jsonl");
        var seed = MutationExecutionRecordJson.FromJson((await File.ReadAllLinesAsync(fixture))[0]);
        seed = new MutationExecutionRecord(seed.Tenant, seed.Subject, "pg-recovery-" + Guid.NewGuid().ToString("N"),
            "req-recovery-" + Guid.NewGuid().ToString("N"), seed.PlanFingerprint, seed.CorrelationId, seed.State, seed.Attempt, 0,
            seed.StartedAt, seed.UpdatedAt, seed.LeaseExpiresAt, seed.Receipt, seed.AffectedRows, seed.AuditAcknowledged, seed.Resolution,
            "v-recovery", "contract-recovery");
        var created = await a.TryCreateAsync(seed);
        var first = await a.TryAcquireRecoveryLeaseAsync(seed.RequestId, "replica-a", TimeSpan.FromMinutes(1));
        Assert.NotNull(first);
        Assert.Null(await b.TryAcquireRecoveryLeaseAsync(seed.RequestId, "replica-b", TimeSpan.FromMinutes(1)));
        await a.ReleaseRecoveryLeaseAsync(first!);
        var second = await b.TryAcquireRecoveryLeaseAsync(seed.RequestId, "replica-b", TimeSpan.FromMinutes(1));
        Assert.NotNull(second);
        Assert.True(second!.Epoch > first!.Epoch);
        var next = created.Record.Transition(MutationExecutionState.InDoubt, DateTimeOffset.UtcNow,
            created.Record.Receipt, created.Record.AffectedRows, "recovered by replica b");
        Assert.Null(await a.TryUpdateWithRecoveryLeaseAsync(created.Record.Version, next, first));
        Assert.NotNull(await b.TryUpdateWithRecoveryLeaseAsync(created.Record.Version, next, second));
    }

    [Fact]
    public async Task ExpiredRecoveryLeaseCanBeTakenOverWithAHigherEpoch()
    {
        var ledger = new PostgresMutationExecutionLedger(_dataSource);
        var fixture = FindRepoFile("src/conformance/mutation-ledger-journal.jsonl");
        var seed = MutationExecutionRecordJson.FromJson((await File.ReadAllLinesAsync(fixture))[0]);
        seed = new MutationExecutionRecord(seed.Tenant, seed.Subject, "pg-recovery-expiry-" + Guid.NewGuid().ToString("N"),
            "req-recovery-expiry-" + Guid.NewGuid().ToString("N"), seed.PlanFingerprint, seed.CorrelationId, seed.State, seed.Attempt, 0,
            seed.StartedAt, seed.UpdatedAt, seed.LeaseExpiresAt, seed.Receipt, seed.AffectedRows, seed.AuditAcknowledged, seed.Resolution);
        await ledger.TryCreateAsync(seed);
        var first = await ledger.TryAcquireRecoveryLeaseAsync(seed.RequestId, "replica-a", TimeSpan.FromMilliseconds(150));
        Assert.NotNull(first);
        await Task.Delay(350);
        var takeover = await ledger.TryAcquireRecoveryLeaseAsync(seed.RequestId, "replica-b", TimeSpan.FromMinutes(1));
        Assert.NotNull(takeover);
        Assert.True(takeover!.Epoch > first!.Epoch);
    }

    private static string FindRepoFile(string relative)
    {
        for (var directory = new DirectoryInfo(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            var candidate = Path.Combine(directory.FullName, relative);
            if (File.Exists(candidate)) return candidate;
        }
        throw new FileNotFoundException("Could not locate repository conformance fixture.", relative);
    }
}
