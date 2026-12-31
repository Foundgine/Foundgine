using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Security;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Mirrored by ExecutionManifestTest.java, including the expected fingerprint.</summary>
public sealed class ExecutionManifestTests
{
    private const string Expected = "c623afde68a77007c8efb0c4668d394595edb0917dd8e235b57d2768a767d77a";

    private const string ExpectedPaged = "10274e4bb3958e55cb4b40b591ff7cae6f05a3d3d10641106f8c9c0c37f5f9fd";

    private static readonly RelationshipId Orders = new(7);

    [Fact]
    public void Fingerprint_matches_the_shared_value() =>
        Assert.Equal(Expected, ExecutionManifest.From(Ir()).Fingerprint);

    [Fact]
    public void Sorted_and_paged_fingerprint_matches_the_shared_value() =>
        Assert.Equal(ExpectedPaged, ExecutionManifest.From(Ir(paged: true)).Fingerprint);

    [Fact]
    public void Sort_direction_limit_offset_and_cursor_change_the_fingerprint()
    {
        Assert.NotEqual(ExpectedPaged, ExecutionManifest.From(Ir(paged: true, ascending: true)).Fingerprint);
        Assert.NotEqual(ExpectedPaged, ExecutionManifest.From(Ir(paged: true, limit: 11)).Fingerprint);
        Assert.NotEqual(ExpectedPaged, ExecutionManifest.From(Ir(paged: true, offset: 6)).Fingerprint);
        Assert.NotEqual(ExpectedPaged, ExecutionManifest.From(Ir(paged: true, after: "cursor")).Fingerprint);
    }

    [Fact]
    public void Reads_through_relationships_are_listed()
    {
        var reads = ExecutionManifest.From(Ir()).Nodes[0].Reads
            .Select(x => string.Join(".", x.Path.Select(p => p.Value)) + ":" + x.Field?.Value);

        Assert.Equal(["7:", "7:4", ":2"], reads);
    }

    [Fact]
    public void A_relationship_without_a_recorded_rule_is_refused() =>
        Assert.Throws<InvalidOperationException>(() => ExecutionManifest.From(Ir(recordRule: false)));

    [Fact]
    public void A_changed_row_rule_changes_the_fingerprint() =>
        Assert.NotEqual(Expected, ExecutionManifest.From(Ir(tenantMember: "OtherId")).Fingerprint);

    [Fact]
    public void And_changed_to_or_changes_the_fingerprint() =>
        Assert.NotEqual(Expected, ExecutionManifest.From(Ir(useOr: true)).Fingerprint);

    [Fact]
    public void Floating_point_values_have_a_shared_canonical_form()
    {
        var baseline = ExecutionManifest.From(Ir()).Fingerprint;
        Assert.NotEqual(baseline, ExecutionManifest.From(Ir(value: 1.5d)).Fingerprint);
        Assert.NotEqual(baseline, ExecutionManifest.From(Ir(value: 1.5f)).Fingerprint);
    }

    private static ExecutionIR Ir(bool recordRule = true, bool useOr = false, string tenantMember = "TenantId",
        object? value = null, bool paged = false, bool ascending = false, int limit = 10, int offset = 5,
        string? after = null)
    {
        var rule = AuthorizationPredicate.Equal(
            AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
            AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), tenantMember));
        SemanticFilterExpression[] parts =
        [
            new SemanticFieldFilter(new FieldId(2), SemanticFilterOperator.Eq, value ?? "active"),
            new SemanticRelationshipFilter(Orders, SemanticRelationshipQuantifier.Some,
                new SemanticFieldFilter(new FieldId(4), SemanticFilterOperator.In, new object[] { 1, 2 }))
        ];
        var options = new SemanticQueryOptions(
            useOr ? new SemanticOrFilter(parts) : new SemanticAndFilter(parts))
        {
            RelatedAuthorization = recordRule ? [new RelatedRowAuthorization(Orders, rule)] : null
        };
        if (paged)
            options = options with
            {
                Order =
                [
                    new SemanticOrderTerm(new FieldId(2),
                        ascending ? SemanticSortDirection.Asc : SemanticSortDirection.Desc),
                    new SemanticOrderTerm(new FieldId(1), SemanticSortDirection.Asc)
                ],
                Limit = limit,
                Offset = offset,
                After = after
            };
        var child = new ExecutionIRNode(2, ExecutionOperation.Traverse, new EntityId(2), [new FieldId(4)],
            Orders, null, [], null, rule);
        var root = new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(1), [new FieldId(2), new FieldId(1)],
            null, null, [child], options, rule);
        return Foundgine.Testing.ExecutionIRTestFactory.Create(root,
            [SecurityInvariantIds.ParameterizedValues, SecurityInvariantIds.AuthorizationRequired]);
    }
}
