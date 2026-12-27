using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Providers.Gateway.Execution;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Gateway.Tests;

public sealed class GatewayTwoPersonApprovalTests
{
    [Fact]
    public async Task OnlyADifferentEligibleSubjectInTheSameTenantCanRedeem()
    {
        var who = new Who { Subject = "alice", Tenant = "t1" };
        var exec = new Exec(who);
        var service = new FoundgineGatewayApprovalService(exec, new InMemoryFoundgineGatewayApprovalStore(), who,
            options: new FoundgineGatewayApprovalOptions(IsApprover: c => c.Subject != "intern"));
        var handle = (await service.CreateAsync(new SemanticMutationOperationGraph([]))).Handle;

        Assert.Null(await service.ExecuteAsync(handle)); // creator
        who.Subject = "intern";
        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => service.ExecuteAsync(handle));
        who.Subject = "bob";
        who.Tenant = "t2";
        Assert.Null(await service.ExecuteAsync(handle));
        Assert.Null(exec.Seen);

        who.Tenant = "t1";
        await service.ExecuteAsync(handle);
        Assert.Equal("alice", exec.Seen!.ApprovedBy);
        Assert.False(exec.Seen.SelfApprovalAllowed);
        Assert.Null(await service.ExecuteAsync(handle)); // one-time
    }

    [Fact]
    public void SelfConfirmationAndTwoPersonCannotBeCombined()
    {
        var who = new Who();
        Assert.Throws<ArgumentException>(() => new FoundgineGatewayApprovalService(new Exec(who),
            new InMemoryFoundgineGatewayApprovalStore(), who,
            options: new FoundgineGatewayApprovalOptions(true, _ => true)));
    }

    private sealed class Who : ISecurityExecutionContextProvider
    {
        public string Subject = "", Tenant = "";
        public SecurityExecutionContext GetSecurityExecutionContext() => new(
            new SecurityWarrant("w", "iss", Subject, "aud", [], SecurityWarrantConstraints.Unrestricted,
                DateTimeOffset.UnixEpoch, DateTimeOffset.MaxValue, "n", "k", null, []), Subject, "aud", Tenant);
    }

    private sealed class Exec(Who who) : IFoundgineGatewayExecution
    {
        public MutationPlanApproval? Seen;
        public MutationPlanApproval ApproveMutation(SemanticMutationOperationGraph g) =>
            new(new SemanticMutationRequest(g, who.GetSecurityExecutionContext()), "id", "fp", who.Subject, DateTimeOffset.UnixEpoch);
        public Task<MutationExecutionResult> ExecuteApprovedMutationAsync(MutationPlanApproval a, Foundgine.Core.Execution.ExecutionContext? c = null, CancellationToken t = default)
        { Seen = a with { Request = a.Request with { Security = who.GetSecurityExecutionContext() } }; return Task.FromResult<MutationExecutionResult>(null!); }
        public Task<Foundgine.Core.Execution.ExecutionResult> ExecuteReadAsync(Foundgine.Core.Semantic.Intent.ReadIntent i, Foundgine.Core.Execution.ExecutionContext? c = null, CancellationToken t = default) => throw new NotSupportedException();
        public MutationDryRunResult DryRunMutation(SemanticMutationOperationGraph g) => throw new NotSupportedException();
        public Task<MutationExecutionResult> ExecuteMutationAsync(SemanticMutationOperationGraph g, Foundgine.Core.Execution.ExecutionContext? c = null, CancellationToken t = default) => throw new NotSupportedException();
    }
}
