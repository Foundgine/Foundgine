using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Security;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.E2E.Tests.Banking;
using Foundgine.Providers.Gateway;
using Foundgine.Providers.EventStore.Schema;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Runtime;
using Foundgine.Runtime.Security.Warrants;
using Npgsql;
using Testcontainers.PostgreSql;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.EventStore.Tests;

/// <summary>The export approval service over PostgreSQL, as two replicas sharing one database.</summary>
public sealed class PostgresGatewayExportApprovalEndToEndTests : IAsyncLifetime
{
    private PostgreSqlContainer _postgres = CreateContainer();

    private static PostgreSqlContainer CreateContainer() => new PostgreSqlBuilder()
        .WithImage("postgres:17.11-alpine")
        .WithDatabase("foundgine").WithUsername("foundgine").WithPassword("foundgine")
        .Build();

    private NpgsqlDataSource _dataSource = null!;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, PlanApproval> _plans = new();

    public async Task InitializeAsync()
    {
        (_postgres, _dataSource) = await PostgresReady.StartAsync(_postgres, CreateContainer);
        await EventStoreMigrator.ApplyAsync(_dataSource);
    }

    public async Task DisposeAsync()
    {
        await _dataSource.DisposeAsync();
        await _postgres.DisposeAsync();
    }

    [Fact]
    public async Task Request_approve_and_execute_across_replicas()
    {
        var first = new Replica(this);
        var second = new Replica(this);
        first.As("alice");
        var receipt = await first.Service.RequestAsync(Request());
        second.As("bob");
        Assert.True(await second.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));

        second.As("alice");
        var result = await second.Service.ExecuteAsync(receipt.Handle);
        Assert.Equal("bob", result!.Receipt!.ApprovedBy);
        first.As("alice");
        Assert.Null(await first.Service.ExecuteAsync(receipt.Handle));

        Assert.Equal(1, second.Provider.ExecutionCount);
        Assert.Equal(0, first.Provider.ExecutionCount);
        Assert.Equal(new[] { "ExportRequested", "ExportApproved", "ExportConsumed", "ExportCompleted" },
            await EvidenceTypes(receipt.ExportId));
    }

    [Fact]
    public async Task Replicas_racing_to_execute_run_the_export_once()
    {
        var first = new Replica(this);
        var second = new Replica(this);
        first.As("alice");
        var receipt = await first.Service.RequestAsync(Request());
        second.As("bob");
        Assert.True(await second.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
        first.As("alice");
        second.As("alice");

        var results = await Task.WhenAll(
            Task.Run(() => first.Service.ExecuteAsync(receipt.Handle)),
            Task.Run(() => second.Service.ExecuteAsync(receipt.Handle)));

        Assert.Equal(1, results.Count(r => r is not null));
        Assert.Equal(1, first.Provider.ExecutionCount + second.Provider.ExecutionCount);
    }

    [Fact]
    public async Task A_revocation_on_one_replica_stops_the_other()
    {
        var first = new Replica(this);
        var second = new Replica(this);
        first.As("alice");
        var receipt = await first.Service.RequestAsync(Request());
        second.As("bob");
        Assert.True(await second.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
        second.As("bob");
        Assert.True(await second.Service.RevokeAsync(receipt.Handle));

        first.As("alice");
        Assert.Null(await first.Service.ExecuteAsync(receipt.Handle));
        Assert.Equal(0, first.Provider.ExecutionCount);
        Assert.Equal(new[] { "ExportRequested", "ExportApproved", "ExportRevoked" },
            await EvidenceTypes(receipt.ExportId));
    }

    [Fact]
    public async Task A_serialized_filtered_plan_runs_on_another_replica()
    {
        var (executor, _, handle) = await ApproveThroughSerializer(o => o);

        Assert.NotNull(await executor.Service.ExecuteAsync(handle));
        Assert.Equal(1, executor.Provider.ExecutionCount);
        // The fingerprint spells out the filter; only its hash may reach an unencrypted column.
        foreach (var table in new[] { "foundgine_gateway_export_approvals", "foundgine_gateway_export_evidence" })
        {
            await using var command = _dataSource.CreateCommand(
                $"SELECT count(*) FROM {table} WHERE length(plan_fingerprint) <> 64");
            Assert.Equal(0L, (long)(await command.ExecuteScalarAsync())!);
        }
    }

    /// <summary>The approval is consumed before execution, so a serializer that loses information burns it.</summary>
    [Theory]
    [InlineData("drops the filter")]
    [InlineData("changes a value type")]
    [InlineData("changes the limit")]
    public async Task A_serializer_that_loses_part_of_the_plan_cannot_run_the_export(string fault)
    {
        var (executor, exportId, handle) = await ApproveThroughSerializer(o => fault switch
        {
            "drops the filter" => o with { Filter = null },
            "changes a value type" => o with
            {
                Filter = new SemanticFieldFilter(new FieldId(5), SemanticFilterOperator.Eq, 7L)
            },
            _ => o with { Limit = 1000 }
        });

        await Assert.ThrowsAsync<InvalidOperationException>(() => executor.Service.ExecuteAsync(handle));

        Assert.Equal(0, executor.Provider.ExecutionCount);
        Assert.Equal(new[] { "ExportRequested", "ExportApproved", "ExportConsumed", "ExportFailed" },
            await EvidenceTypes(exportId));
    }

    private async Task<(Replica Executor, string ExportId, string Handle)> ApproveThroughSerializer(
        Func<SemanticQueryOptions, SemanticQueryOptions> onDecode)
    {
        var first = new Replica(this, new JsonPlans(o => o));
        var second = new Replica(this, new JsonPlans(onDecode));
        var request = Request() with
        {
            Options = new SemanticQueryOptions(
                new SemanticFieldFilter(new FieldId(5), SemanticFilterOperator.Eq, 7), Limit: 10)
        };
        first.As("alice");
        var receipt = await first.Service.RequestAsync(request);
        first.As("bob");
        Assert.True(await first.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
        second.As("alice");
        return (second, receipt.ExportId, receipt.Handle);
    }

    private static SemanticRequest Request() => new(
        BankingSemanticModel.Customer, [new SemanticSelection(new FieldId(2), null, [])]);

    private async Task<string[]> EvidenceTypes(string exportId)
    {
        await using var command = _dataSource.CreateCommand(
            "SELECT event_type FROM foundgine_gateway_export_evidence WHERE export_id = @id ORDER BY occurred_at");
        command.Parameters.AddWithValue("id", exportId);
        await using var rows = await command.ExecuteReaderAsync();
        var types = new List<string>();
        while (await rows.ReadAsync()) types.Add(rows.GetString(0));
        return [.. types];
    }

    private sealed class Replica
    {
        private readonly RSA _key = RSA.Create(2048);
        private SecurityExecutionContext? _caller;
        private readonly FoundgineEngine _engine;

        public CountingProvider Provider { get; } = new();
        public FoundgineGatewayExportApprovalService Service { get; }

        public Replica(PostgresGatewayExportApprovalEndToEndTests database,
            IFoundgineGatewayExportPlanCodec? plans = null)
        {
            var options = new FoundgineOptions
            {
                Model = BankingSemanticModel.Build(),
                AuthorizationPolicy = new Policy(),
                WarrantKeyResolver = new Keys(_key),
                ExpectedWarrantIssuer = "issuer",
                WarrantReplayStore = new MemorySecurityWarrantReplayStore(),
                WarrantRevocationStore = new MemorySecurityWarrantRevocationStore()
            };
            _engine = new FoundgineEngine(options, new Compiler(), Provider);
            var codec = new EncryptingFoundgineGatewayExportPlanCodec(
                plans ?? new SharedPlans(database._plans), new PlanKey());
            Service = new FoundgineGatewayExportApprovalService(
                _engine, new PostgresFoundgineGatewayExportApprovalStore(database._dataSource, codec),
                new CallerProvider(() => _caller!), new Events(),
                new FoundgineGatewayExportApprovalOptions(
                    c => c.Subject == "bob", (subject, _) => subject == "bob"));
        }

        /// <summary>Switches caller and issues a fresh single-use warrant.</summary>
        public void As(string subject)
        {
            var grants = _engine.DescribeCapabilityContract().Capabilities
                .Where(c => c.Operation == "read")
                .Select(c => new CapabilityGrant(c.Id, "read"))
                .Append(new CapabilityGrant("Customer.Export", "export"))
                .ToList();
            var now = DateTimeOffset.UtcNow;
            var warrant = SecurityWarrantSigner.Sign(new SecurityWarrant(
                Guid.NewGuid().ToString("N"), "issuer", subject, "api", grants,
                SecurityWarrantConstraints.Unrestricted, now.AddMinutes(-1), now.AddMinutes(10),
                Guid.NewGuid().ToString("N"), "k", null, []), _key);
            _caller = new SecurityExecutionContext(warrant, subject, "api", "t1");
        }
    }

    /// <summary>Test double for the host serializer: keeps plans in memory, visible to both replicas.</summary>
    private sealed class SharedPlans(
        System.Collections.Concurrent.ConcurrentDictionary<string, PlanApproval> plans) : IFoundgineGatewayExportPlanCodec
    {
        public string EncodePlan(PlanApproval plan)
        {
            var key = Guid.NewGuid().ToString("N");
            plans[key] = plan;
            return key;
        }

        public PlanApproval DecodePlan(string payload) => plans[payload];
    }

    private sealed class PlanKey : IFoundgineGatewayApprovalKeyProvider
    {
        public string CurrentKeyId => "test";
        public byte[] GetKey(string keyId) => new byte[32];
    }

    private sealed class Policy : IExplicitNamedOperationPolicy
    {
        public bool CanAccessEntity(EntityId entityId) => true;
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => true;
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => true;

        public AuthorizationDecision GetEntityAccess(
            EntityId entityId, AuthorizationOperation operation, AuthorizationOperationName? name) =>
            name is null || entityId == BankingSemanticModel.Customer
                ? AuthorizationDecision.Allowed
                : AuthorizationDecision.Denied;
    }

    private sealed class CallerProvider(Func<SecurityExecutionContext> current) : ISecurityExecutionContextProvider
    {
        public SecurityExecutionContext GetSecurityExecutionContext() => current();
    }

    private sealed class Events : IFoundgineGatewayEventPublisher
    {
        public ValueTask PublishAsync(FoundgineGatewayEventType type, string subject, string? correlationId = null,
            string? providerId = null, IReadOnlyDictionary<string, string>? attributes = null,
            CancellationToken cancellationToken = default) => ValueTask.CompletedTask;
    }

    private sealed class Keys(RSA key) : ISecurityWarrantKeyResolver
    {
        public RSA Resolve(string keyId) => key;
    }

    private sealed class Compiler : IProviderPlanCompiler, ISecurityInvariantProviderCompiler,
        IProviderSecurityConformanceEvaluator
    {
        public IReadOnlyCollection<string> PreservedSecurityInvariants =>
            SecurityInvariantRegistry.AllInvariants.Select(x => x.Id).ToArray();

        public ProviderSecurityConformanceResult Evaluate(ExecutionIR ir, ProviderPlan plan) =>
            new(plan.Provider, ir.RequiredSecurityInvariants,
                ir.RequiredSecurityInvariants.Where(PreservedSecurityInvariants.Contains).ToArray(),
                Array.Empty<string>());

        public ProviderPlan Compile(ExecutionIR ir) => new Plan();
    }

    private sealed class CountingProvider : IExecutionProvider
    {
        public int ExecutionCount { get; private set; }

        public Task<ExecutionResult> ExecuteAsync(ProviderPlan plan, ExecutionContext context,
            CancellationToken cancellationToken = default)
        {
            ExecutionCount++;
            return Task.FromResult(new ExecutionResult(
                [new ExecutionRow(new Dictionary<string, object?> { ["Name"] = "Alice" })],
                Evidence: ExecutionEvidenceFactory.Create("test", "placeholder", [1], 1, 0)));
        }
    }

    private sealed record Plan() : ProviderPlan("test");
}
