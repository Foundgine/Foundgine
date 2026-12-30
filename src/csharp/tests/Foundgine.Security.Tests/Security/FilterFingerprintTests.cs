using System.Security.Cryptography;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Planning;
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

/// <summary>A fingerprint that binds a request to a decision must change when its filter changes.</summary>
public sealed class FilterFingerprintTests
{
    [Fact]
    public async Task An_approval_does_not_carry_over_to_a_different_filter()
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
        SemanticMutationRequest Request(SemanticFilterOperator op, int id) => new(new SemanticMutationOperationGraph([
            SemanticMutationBuilder.Update(customer, [new SemanticMutationField(new FieldId(2), "a")],
                new SemanticFieldFilter(new FieldId(1), op, id))]), security);

        var approval = engine.Approve(Request(SemanticFilterOperator.Eq, 1), "mallory");
        var swapped = approval with { Request = Request(SemanticFilterOperator.Neq, 999) };

        await Assert.ThrowsAsync<InvalidOperationException>(() => engine.ExecuteApprovedAsync(swapped));
        Assert.Equal(0, provider.Calls);
    }

    [Fact]
    public void Execution_ir_fingerprint_covers_filter_contents()
    {
        static string Of(SemanticFilterExpression filter) => ExecutionIRFingerprint.Create(
            Foundgine.Testing.ExecutionIRTestFactory.Create(
                new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(1), [new FieldId(1)], null, null, [],
                    new SemanticQueryOptions(filter)), []));

        var eq = new SemanticFieldFilter(new FieldId(1), SemanticFilterOperator.Eq, 1);
        var other = eq with { Value = 2 };
        SemanticFilterExpression[] filters =
        [
            eq, other, eq with { Field = new FieldId(2) }, eq with { Operator = SemanticFilterOperator.Neq },
            new SemanticAndFilter([eq, other]), new SemanticOrFilter([eq, other]),
            new SemanticRelationshipFilter(new RelationshipId(1), SemanticRelationshipQuantifier.Some, eq),
            new SemanticRelationshipFilter(new RelationshipId(1), SemanticRelationshipQuantifier.None, eq),
            new SemanticAggregateFilter(new RelationshipId(1), SemanticFilterAggregate.Count, null,
                SemanticAggregateFilterOperator.Gt, 1),
            new SemanticAggregateFilter(new RelationshipId(1), SemanticFilterAggregate.Count, null,
                SemanticAggregateFilterOperator.Gt, 1, eq)
        ];

        Assert.Equal(filters.Length, filters.Select(Of).Distinct().Count());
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
