using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Extensions.Temporal.Mcp;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class FoundgineTemporalToolsTests
{
    private sealed class Caller : ISecurityExecutionContextProvider
    {
        public SecurityExecutionContext? Current { get; set; }
        public SecurityExecutionContext? GetSecurityExecutionContext() => Current;
        public void Set(string subject, string tenant) => Current = new SecurityExecutionContext(
            new SecurityWarrant("w", "issuer", subject, "foundgine", [], SecurityWarrantConstraints.Unrestricted,
                DateTimeOffset.UtcNow.AddMinutes(-1), DateTimeOffset.UtcNow.AddMinutes(5), "nonce", "key", null, []),
            subject, "foundgine", tenant);
    }

    private sealed class Engine : IFoundgineWorkflowStarter, IFoundgineWorkflowControl
    {
        public HashSet<string> Ids { get; } = [];
        public List<string> Cancelled { get; } = [];
        public List<FoundgineApprovalDecision> Decisions { get; } = [];

        public string WorkflowId(string tenantId, string process, string businessKey) => $"{tenantId}/{process}/{businessKey}";
        public Task<FoundgineWorkflowStartResult> StartAsync(FoundgineWorkflowStartRequest request, CancellationToken cancellationToken = default)
        {
            var id = WorkflowId(request.TenantId, request.Process, request.BusinessKey);
            return Task.FromResult(new FoundgineWorkflowStartResult(id, !Ids.Add(id)));
        }
        public Task<FoundgineWorkflowStartResult> StartFederatedAsync(FoundgineFederatedWorkflowStartRequest request, CancellationToken cancellationToken = default) =>
            throw new NotSupportedException();
        public Task<FoundgineWorkflowDescription?> DescribeAsync(string workflowId, CancellationToken cancellationToken = default) =>
            Task.FromResult(Ids.Contains(workflowId) ? new FoundgineWorkflowDescription("Running", null) : null);
        public Task<bool> SignalDecisionAsync(string workflowId, FoundgineApprovalDecision decision, CancellationToken cancellationToken = default)
        {
            if (!Ids.Contains(workflowId)) return Task.FromResult(false);
            Decisions.Add(decision);
            return Task.FromResult(true);
        }
        public Task<bool> CancelAsync(string workflowId, CancellationToken cancellationToken = default)
        {
            if (!Ids.Contains(workflowId)) return Task.FromResult(false);
            Cancelled.Add(workflowId);
            return Task.FromResult(true);
        }
    }

    [Fact]
    public async Task Mcp_tools_use_the_host_identity_and_guard_decisions()
    {
        var caller = new Caller();
        var engine = new Engine();
        var operations = new FoundgineTemporalOperations(engine, engine, caller);
        var settings = new FoundgineTemporalMcpSettings(c => c.Subject == "bob", 1024);
        var tools = new FoundgineTemporalMcpTools(operations, settings);
        var decide = new FoundgineTemporalDecisionMcpTool(operations, settings);

        Assert.True((await tools.Status("order", "k1")).IsError);

        caller.Set("alice", "t1");
        Assert.NotEqual(true, (await tools.Start("order", "k1")).IsError);
        Assert.True((await decide.Decide("order", "k1", "create", true)).IsError);
        Assert.Empty(engine.Decisions);

        caller.Set("bob", "t1");
        Assert.NotEqual(true, (await decide.Decide("order", "k1", "create", true)).IsError);
        Assert.Equal("bob", Assert.Single(engine.Decisions).DecidedBy);
        Assert.NotEqual(true, (await tools.Cancel("order", "k1")).IsError);
        Assert.Equal("t1/order/k1", Assert.Single(engine.Cancelled));

        // Without a planner the open workflow intent fails closed.
        var intents = new FoundgineTemporalIntentMcpTool(operations, settings);
        Assert.True((await intents.Submit("approve the order", "k3")).IsError);

        caller.Set("alice", "t2");
        Assert.True((await tools.Status("order", "k1")).IsError);
        Assert.True((await tools.Cancel("order", "k1")).IsError);
    }
}
