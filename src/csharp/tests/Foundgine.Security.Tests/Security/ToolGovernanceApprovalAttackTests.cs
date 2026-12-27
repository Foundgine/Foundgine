using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Runtime.ControlPlane;
using Foundgine.Runtime.ControlPlane.Approvals;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.ControlPlane.PolicyGateway;
using Foundgine.Runtime.ControlPlane.RiskScoring;
using Foundgine.Runtime.ControlPlane.ToolRegistry;
using Foundgine.Runtime.Routing;
using Xunit;

namespace Foundgine.Security.Tests;

public sealed class ToolGovernanceApprovalAttackTests
{
    private readonly InMemoryApprovalStore _approvals = new();
    private readonly InMemoryToolRegistry _registry = new();
    private readonly SwitchableRule _policy = new();
    private readonly ToolCallGovernor _governor;

    public ToolGovernanceApprovalAttackTests()
    {
        Register("orders.cancel", ToolStatus.Active);
        Register("payments.refund", ToolStatus.Active);
        _governor = new ToolCallGovernor(_registry, new CompositeRiskScorer(), new DefaultPolicyGateway([_policy]),
            _approvals, new DefaultRoutingEngine(), new InMemoryAuditLog());
    }

    [Fact]
    public void An_approval_works_once()
    {
        var alice = Caller("alice", "t1");
        var id = OpenAndGrant(alice, "boss");

        Assert.Equal(PolicyOutcome.Allow, Resume("orders.cancel", alice, id));
        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", alice, id));
    }

    [Fact]
    public void An_approval_cannot_be_moved_to_another_tool_caller_or_tenant()
    {
        var alice = Caller("alice", "t1");
        var id = OpenAndGrant(alice, "boss");

        Assert.Equal(PolicyOutcome.Deny, Resume("payments.refund", alice, id));
        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", Caller("mallory", "t1"), id));
        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", Caller("alice", "t2"), id));
        // none of those refusals spent it
        Assert.Equal(PolicyOutcome.Allow, Resume("orders.cancel", alice, id));
    }

    [Fact]
    public void Callers_cannot_approve_themselves()
    {
        var alice = Caller("alice", "t1");

        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", alice, OpenAndGrant(alice, "alice")));
    }

    [Fact]
    public void One_approver_cannot_count_twice()
    {
        var grant = new ApprovalGrant("boss", true, null, DateTimeOffset.UtcNow);

        var request = ApprovalRequest.Create("a", "f", 2).WithGrant(grant).WithGrant(grant);

        Assert.Equal(ApprovalStatus.Pending, request.Status);
    }

    [Fact]
    public void Policy_and_tool_status_are_checked_again_on_resume()
    {
        var alice = Caller("alice", "t1");
        var id = OpenAndGrant(alice, "boss");

        _policy.Decision = PolicyDecision.Deny("p", "changed");
        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", alice, id));

        _policy.Decision = PolicyDecision.Allow("p", "ok");
        Register("orders.cancel", ToolStatus.Disabled);
        Assert.Equal(PolicyOutcome.Deny, Resume("orders.cancel", alice, id));
    }

    private void Register(string name, ToolStatus status) =>
        _registry.Register(new ToolDescriptor(name, [], RiskTier.High, status));

    private string OpenAndGrant(SecurityExecutionContext who, string approver)
    {
        var id = _governor.Govern("orders.cancel", who).PendingApproval!.ApprovalId;
        _approvals.RecordDecision(id, new ApprovalGrant(approver, true, null, DateTimeOffset.UtcNow));
        return id;
    }

    private PolicyOutcome Resume(string tool, SecurityExecutionContext who, string id) =>
        _governor.ResumeAfterApproval(tool, who, id).Outcome;

    private static SecurityExecutionContext Caller(string subject, string tenant)
    {
        var warrant = new SecurityWarrant("w", "issuer", subject, "api", [], SecurityWarrantConstraints.Unrestricted,
            DateTimeOffset.UtcNow.AddMinutes(-1), DateTimeOffset.UtcNow.AddMinutes(5), "nonce", "key", null, []);
        return new SecurityExecutionContext(warrant, subject, "api", tenant, null);
    }

    private sealed class SwitchableRule : IPolicyRule
    {
        public PolicyDecision Decision { get; set; } = PolicyDecision.RequireApproval("p", "needs a human");

        public PolicyDecision Evaluate(ToolDescriptor tool, SecurityExecutionContext security, RiskScore riskScore) =>
            Decision;
    }
}
