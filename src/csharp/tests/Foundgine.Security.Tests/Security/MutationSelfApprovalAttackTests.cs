using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Capabilities;
using Foundgine.Runtime.Security.Warrants;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Attack test: one identity must not be able to approve a mutation and then execute it.</summary>
public sealed class MutationSelfApprovalAttackTests
{
    [Fact]
    public async Task Engine_refuses_self_approved_execution_unless_the_host_allows_it()
    {
        var customer = new EntityId(1);
        var model = new SemanticModelBuilder().Entity(customer, "Customer", c => c
            .Identity(new FieldId(1), "Id").Field(new FieldId(2), "Name", typeof(string))).Build();
        var policy = new AllowAllSemanticAuthorizationPolicy();
        var grants = SemanticCapabilityContractDiscovery.Describe(model, policy).Capabilities
            .Select(c => new CapabilityGrant(c.Id, c.Operation)).ToArray();
        var key = RSA.Create(2048);
        var warrant = SecurityWarrantSigner.Sign(new SecurityWarrant("w1", "issuer", "alice", "mcp", grants,
            SecurityWarrantConstraints.Unrestricted, DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddMinutes(5), Guid.NewGuid().ToString("N"), "wk", null, []), key);
        var security = new SecurityExecutionContext(warrant, "alice", "mcp", "t1", null);
        var columns = new Dictionary<FieldId, ColumnId?> { [new FieldId(1)] = new ColumnId(11), [new FieldId(2)] = new ColumnId(12) };
        var entity = new MutationEntitySchema(customer, "Customer", columns.Values.Select(x => x!.Value).ToHashSet(), columns, new ColumnId(11));
        var provider = new Provider();
        var engine = new FoundgineMutationEngine(new Schema(entity), policy, provider, model,
            new Keys(key), "issuer", new MemorySecurityWarrantReplayStore(), null, new MemorySecurityWarrantRevocationStore());
        var request = new SemanticMutationRequest(new SemanticMutationOperationGraph([
            SemanticMutationBuilder.Update(customer, [new SemanticMutationField(new FieldId(2), "a")],
                new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.Eq, 1))]), security);

        // Reproduce the engine-level authenticity gap: obtain only the public plan
        // fingerprint, then manufacture the approval record without calling Approve.
        // The executor is alice, while the forged approver is mallory, so this does
        // not exercise or bypass the separate self-approval guard.
        var dryRun = engine.DryRun(request);
        var forged = new MutationPlanApproval(request, "forged-approval",
            dryRun.PlanFingerprint, "mallory", DateTimeOffset.UtcNow);
        await engine.ExecuteApprovedAsync(forged);
        Assert.Equal(1, provider.Calls);

        // The forged execution above correctly consumed its single-use warrant.
        // Use a fresh signed warrant for the independent self-approval scenarios;
        // keep the same replay store so nonce reuse remains observable.
        provider.Calls = 0;
        var selfApprovalWarrant = SecurityWarrantSigner.Sign(
            new SecurityWarrant("w2", "issuer", "alice", "mcp", grants,
                SecurityWarrantConstraints.Unrestricted, DateTimeOffset.UtcNow.AddMinutes(-1),
                DateTimeOffset.UtcNow.AddMinutes(5), Guid.NewGuid().ToString("N"), "wk", null, []), key);
        var selfApprovalSecurity = new SecurityExecutionContext(selfApprovalWarrant, "alice", "mcp", "t1", null);
        var selfApprovalRequest = new SemanticMutationRequest(new SemanticMutationOperationGraph([
            SemanticMutationBuilder.Update(customer, [new SemanticMutationField(new FieldId(2), "a")],
                new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.Eq, 1))]), selfApprovalSecurity);

        var approval = engine.Approve(selfApprovalRequest, "alice");
        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => engine.ExecuteApprovedAsync(approval));
        Assert.Equal(0, provider.Calls);

        await engine.ExecuteApprovedAsync(approval with { SelfApprovalAllowed = true });
        Assert.Equal(1, provider.Calls);
    }

    private sealed class Keys(RSA key) : ISecurityWarrantKeyResolver { public RSA Resolve(string id) => key; }
    private sealed class Schema(MutationEntitySchema e) : IMutationSchema
    {
        public MutationEntitySchema GetEntity(EntityId id) => e;
        public MutationRelationshipSchema GetRelationship(RelationshipId id) => throw new KeyNotFoundException();
    }
    private sealed class Provider : IMutationBatchExecutionProvider, IMutationSecurityConformanceEvaluator
    {
        public int Calls;
        public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context)
        { Calls++; return new MutationBatchResult([new MutationResult(1)]); }
        public MutationSecurityConformanceResult Evaluate(ExecutionMutationIR ir) =>
            new(GetType().FullName!, ir.RequiredSecurityInvariants, []);
    }
}
