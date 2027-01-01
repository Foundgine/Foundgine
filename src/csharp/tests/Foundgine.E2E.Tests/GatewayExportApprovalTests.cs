using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Security;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.E2E.Tests.Banking;
using Foundgine.Providers.Gateway;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Runtime;
using Foundgine.Runtime.Security.Warrants;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.E2E.Tests;

/// <summary>Export approval boundary: engine enforcement and the gateway approval lifecycle together.</summary>
public sealed class GatewayExportApprovalTests
{
    [Fact]
    public async Task Independent_approval_lets_the_requester_export_once_with_evidence()
    {
        var h = new Harness();
        var handle = await h.RequestAndApprove();

        h.As("alice");
        var result = await h.Service.ExecuteAsync(handle);

        Assert.NotNull(result);
        Assert.Equal("bob", result!.Receipt!.ApprovedBy);
        Assert.Equal(1, h.Provider.ExecutionCount);
        Assert.Null(await h.Service.ExecuteAsync(handle));
        Assert.Equal(1, h.Provider.ExecutionCount);
        Assert.Equal(
            new[] { "ExportRequested", "ExportApproved", "ExportConsumed", "ExportCompleted" },
            h.Store.Evidence.Select(e => e.EventType).ToArray());
        Assert.Equal("bob", h.Store.Evidence[1].Subject);
        Assert.All(h.Store.Evidence, e => Assert.Equal("alice", e.RequestedBy));
    }

    [Fact]
    public async Task Read_access_without_the_export_capability_cannot_request()
    {
        var h = new Harness();
        h.Policy.Exportable.Clear();
        h.As("alice");

        await Assert.ThrowsAnyAsync<Exception>(async () => await h.Service.RequestAsync(Harness.Request()));
        Assert.Equal("ExportRequestRefused", Assert.Single(h.Store.Evidence).EventType);
        Assert.Equal(0, h.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Nested_entity_without_export_refuses_the_whole_request()
    {
        var h = new Harness();
        // The warrant grants Account export, so only the policy refuses: the child must not be silently dropped.
        h.As("alice", extraEntity: "Account");
        var refused = await Assert.ThrowsAsync<UnauthorizedAccessException>(
            async () => await h.Service.RequestAsync(Harness.NestedRequest()));
        Assert.Equal("Export refused: part of the request is not permitted.", refused.Message);

        h.Policy.Exportable.Add(BankingSemanticModel.Account);
        h.As("alice", extraEntity: "Account");
        Assert.NotNull(await h.Service.RequestAsync(Harness.NestedRequest()));
    }

    [Fact]
    public async Task A_hidden_field_refuses_the_whole_request_instead_of_being_dropped()
    {
        var h = new Harness();
        h.Policy.Hidden.Add(new FieldId(2));
        h.As("alice");
        var request = new SemanticRequest(BankingSemanticModel.Customer,
        [
            new SemanticSelection(new FieldId(1), null, []),
            new SemanticSelection(new FieldId(2), null, [])
        ]);

        var refused = await Assert.ThrowsAsync<UnauthorizedAccessException>(
            async () => await h.Service.RequestAsync(request));
        Assert.Equal("Export refused: part of the request is not permitted.", refused.Message);
    }

    [Fact]
    public async Task A_policy_without_explicit_named_operations_cannot_export()
    {
        var h = new Harness(new CoarsePolicy());
        h.As("alice");

        await Assert.ThrowsAsync<UnauthorizedAccessException>(
            async () => await h.Service.RequestAsync(Harness.Request()));
    }

    [Fact]
    public async Task A_read_only_warrant_such_as_an_agent_delegation_cannot_export()
    {
        var h = new Harness();
        h.As("alice", exportGrant: false);

        await Assert.ThrowsAsync<UnauthorizedAccessException>(
            async () => await h.Service.RequestAsync(Harness.Request()));
    }

    [Fact]
    public async Task Requester_cannot_approve_and_only_an_eligible_same_tenant_subject_can()
    {
        var h = new Harness();
        h.As("alice");
        var receipt = await h.Service.RequestAsync(Harness.Request());

        h.Approvers.Add("alice");
        Assert.False(await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));

        h.As("mallory");
        await Assert.ThrowsAsync<UnauthorizedAccessException>(
            async () => await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));

        h.As("bob", tenant: "t2");
        Assert.False(await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));

        h.As("bob");
        Assert.False(await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint + "x"));
        var review = await h.Service.ReviewAsync(receipt.Handle);
        Assert.Equal("alice", review!.RequestedBy);
        Assert.Null(review.Request.Security);
        Assert.True(await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
    }

    [Fact]
    public async Task Approver_cannot_execute_and_unapproved_requests_do_not_run()
    {
        var h = new Harness();
        h.As("alice");
        var pending = await h.Service.RequestAsync(Harness.Request());
        Assert.Null(await h.Service.ExecuteAsync(pending.Handle));

        var approved = await h.RequestAndApprove();
        h.As("bob");
        Assert.Null(await h.Service.ExecuteAsync(approved));
        Assert.Equal(0, h.Provider.ExecutionCount);
    }

    [Theory]
    [InlineData("revoke")]
    [InlineData("reject")]
    [InlineData("expire")]
    public async Task Revoked_rejected_and_expired_requests_never_run(string how)
    {
        var h = new Harness();
        h.As("alice");
        var receipt = await h.Service.RequestAsync(Harness.Request());
        h.As("bob");
        if (how == "reject")
            Assert.True(await h.Service.RejectAsync(receipt.Handle));
        else
            Assert.True(await h.Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
        if (how == "revoke")
            Assert.True(await h.Service.RevokeAsync(receipt.Handle));
        if (how == "expire")
            h.Clock.Now += TimeSpan.FromMinutes(11);

        h.As("alice");
        Assert.Null(await h.Service.ExecuteAsync(receipt.Handle));
        Assert.Equal(0, h.Provider.ExecutionCount);
    }

    [Fact]
    public async Task Export_capability_withdrawn_after_approval_stops_execution_and_burns_the_approval()
    {
        var h = new Harness();
        var handle = await h.RequestAndApprove();
        h.Policy.Exportable.Clear();
        h.As("alice");

        await Assert.ThrowsAnyAsync<Exception>(() => h.Service.ExecuteAsync(handle));

        Assert.Equal(0, h.Provider.ExecutionCount);
        Assert.Equal("ExportFailed", h.Store.Evidence[^1].EventType);
        h.Policy.Exportable.Add(BankingSemanticModel.Customer);
        h.As("alice");
        Assert.Null(await h.Service.ExecuteAsync(handle));
    }

    [Fact]
    public async Task A_row_rule_that_changes_after_approval_stops_execution()
    {
        var h = new Harness();
        var handle = await h.RequestAndApprove();
        h.Policy.ExportRows = AuthorizationPredicate.Constant("closed");
        h.As("alice");

        await Assert.ThrowsAsync<InvalidOperationException>(() => h.Service.ExecuteAsync(handle));
        Assert.Equal(0, h.Provider.ExecutionCount);
    }

    [Fact]
    public async Task The_export_row_rule_is_part_of_the_approved_plan()
    {
        var h = new Harness();
        h.As("alice");
        var open = await h.Service.RequestAsync(Harness.Request());
        h.Policy.ExportRows = AuthorizationPredicate.Constant("closed");
        h.As("alice");
        var narrowed = await h.Service.RequestAsync(Harness.Request());

        Assert.NotEqual(open.PlanFingerprint, narrowed.PlanFingerprint);
    }

    [Fact]
    public async Task An_approver_who_is_no_longer_eligible_stops_execution()
    {
        var h = new Harness();
        var handle = await h.RequestAndApprove();
        h.Approvers.Remove("bob");
        h.As("alice");

        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => h.Service.ExecuteAsync(handle));
        Assert.Equal(0, h.Provider.ExecutionCount);
    }

    private sealed class Harness
    {
        private readonly RSA _key = RSA.Create(2048);
        private SecurityExecutionContext? _caller;

        public Policy Policy { get; } = new();
        public HashSet<string> Approvers { get; } = ["bob"];
        public CountingProvider Provider { get; } = new();
        public InMemoryFoundgineGatewayExportApprovalStore Store { get; } = new();
        public ManualTime Clock { get; } = new();
        public FoundgineGatewayExportApprovalService Service { get; }
        private readonly FoundgineEngine _engine;

        public Harness(ISemanticAuthorizationPolicy? policy = null)
        {
            var options = new FoundgineOptions
            {
                Model = BankingSemanticModel.Build(),
                AuthorizationPolicy = policy ?? Policy,
                WarrantKeyResolver = new Keys(_key),
                ExpectedWarrantIssuer = "issuer",
                WarrantReplayStore = new MemorySecurityWarrantReplayStore(),
                WarrantRevocationStore = new MemorySecurityWarrantRevocationStore()
            };
            _engine = new FoundgineEngine(options, new Compiler(), Provider);
            Service = new FoundgineGatewayExportApprovalService(
                _engine, Store, new CallerProvider(() => _caller!), new Events(),
                new FoundgineGatewayExportApprovalOptions(
                    c => Approvers.Contains(c.Subject),
                    (subject, _) => Approvers.Contains(subject)),
                Clock);
        }

        /// <summary>Switches caller and issues a fresh single-use warrant.</summary>
        public void As(string subject, string tenant = "t1", bool exportGrant = true, string? extraEntity = null)
        {
            var grants = _engine.DescribeCapabilityContract().Capabilities
                .Where(c => c.Operation == "read")
                .Select(c => new CapabilityGrant(c.Id, "read"))
                .ToList();
            if (exportGrant)
            {
                grants.Add(new CapabilityGrant("Customer.Export", "export"));
                if (extraEntity is not null)
                    grants.Add(new CapabilityGrant(extraEntity + ".Export", "export"));
            }

            var now = DateTimeOffset.UtcNow;
            var warrant = SecurityWarrantSigner.Sign(new SecurityWarrant(
                Guid.NewGuid().ToString("N"), "issuer", subject, "api", grants,
                SecurityWarrantConstraints.Unrestricted, now.AddMinutes(-1), now.AddMinutes(10),
                Guid.NewGuid().ToString("N"), "k", null, []), _key);
            _caller = new SecurityExecutionContext(warrant, subject, "api", tenant);
        }

        public async Task<string> RequestAndApprove()
        {
            As("alice");
            var receipt = await Service.RequestAsync(Request());
            As("bob");
            Assert.True(await Service.ApproveAsync(receipt.Handle, receipt.PlanFingerprint));
            return receipt.Handle;
        }

        public static SemanticRequest Request() => new(
            BankingSemanticModel.Customer, [new SemanticSelection(new FieldId(2), null, [])]);

        public static SemanticRequest NestedRequest() => new(
            BankingSemanticModel.Customer,
            [
                new SemanticSelection(new FieldId(2), null, []),
                new SemanticSelection(null, BankingSemanticModel.CustomerAccounts,
                    [new SemanticSelection(new FieldId(3), null, [])])
            ]);
    }

    private sealed class Policy : IExplicitNamedOperationPolicy
    {
        public HashSet<EntityId> Exportable { get; } = [BankingSemanticModel.Customer];
        public AuthorizationPredicate? ExportRows { get; set; }

        public bool CanAccessEntity(EntityId entityId) => true;
        public HashSet<FieldId> Hidden { get; } = [];
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => !Hidden.Contains(fieldId);
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => true;

        public AuthorizationDecision GetEntityAccess(
            EntityId entityId, AuthorizationOperation operation, AuthorizationOperationName? name)
        {
            if (name is null) return AuthorizationDecision.Allowed;
            if (!Exportable.Contains(entityId)) return AuthorizationDecision.Denied;
            return ExportRows is null ? AuthorizationDecision.Allowed : AuthorizationDecision.Conditional(ExportRows);
        }
    }

    /// <summary>Grants reads and does not distinguish named operations.</summary>
    private sealed class CoarsePolicy : ISemanticAuthorizationPolicy
    {
        public bool CanAccessEntity(EntityId entityId) => true;
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => true;
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => true;
    }

    private sealed class ManualTime : TimeProvider
    {
        public DateTimeOffset Now = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => Now;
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
