using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Resolution;
using Foundgine.Core.Semantic.Intent;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>Two relationships may share one target type; the role chosen by grounding must survive.</summary>
public sealed class LexicalRoleGroundingTests
{
    private static readonly EntityId Customer = new(1);
    private static readonly EntityId Address = new(2);
    private static readonly RelationshipId Billing = new(11);
    private static readonly RelationshipId Shipping = new(12);

    [Fact]
    public void City_stays_under_the_named_role_in_either_declaration_order()
    {
        foreach (var billingFirst in new[] { true, false })
        foreach (var role in new[] { "Shipping", "Billing" })
        foreach (var query in new[] { $"{role} City", $"Customer {role} City" })
            Assert.Equal(new[] { role }, CityParents(Contract(billingFirst), query));
    }

    [Fact]
    public void Both_named_roles_are_preserved_as_sibling_paths_in_either_order()
    {
        foreach (var billingFirst in new[] { true, false })
        foreach (var query in new[] { "Shipping City Billing City", "Billing City Shipping City" })
        {
            var selections = new SemanticLexicalReadIntentGrounder(Contract(billingFirst), Resolver(Contract(billingFirst)))
                .Ground(query).Selections;
            var cityBranches = selections
                .Where(x => x.EffectiveChildren.Any(y => y.Field == "City"))
                .OrderBy(x => x.Relationship, StringComparer.Ordinal)
                .ToArray();
            Assert.Equal(new[] { "Billing", "Shipping" }, cityBranches.Select(x => x.Relationship));
            Assert.All(cityBranches, branch =>
                Assert.Equal(new[] { "City" }, branch.EffectiveChildren.Select(x => x.Field)));
        }
    }

    [Fact]
    public void Both_named_roles_survive_compilation_into_the_operation_graph()
    {
        var contract = Contract(billingFirst: true);
        var intent = new SemanticLexicalReadIntentGrounder(contract, Resolver(contract))
            .Ground("Shipping City Billing City");

        var graph = new ReadIntentCompiler(contract).CompileOperationGraph(intent);
        var traversedRelationships = graph.Nodes
            .Where(node => node.ViaRelationship is not null)
            .Select(node => node.ViaRelationship!.Value)
            .ToHashSet();

        Assert.True(traversedRelationships.SetEquals([Billing, Shipping]));
        Assert.Equal(2, graph.Nodes.Count(node => node.EntityId == Address));
    }

    [Fact]
    public void Unnamed_role_asks_and_offers_both_city_paths()
    {
        foreach (var billingFirst in new[] { true, false })
        {
            var decision = Resolver(Contract(billingFirst)).Ground("Customer City");

            Assert.Equal(GroundingOutcome.RequiresClarification, decision.Outcome);

            var routes = decision.CompetingInterpretations
                .Where(x => x.Steps[1].Candidate.Kind == SemanticLexicalCandidateKind.Field)
                .Select(x => x.Steps[1].BridgingPath[0].RelationshipId!.Value)
                .ToHashSet();

            Assert.True(routes.SetEquals([Billing, Shipping]));
        }
    }

    [Fact]
    public void Traversal_step_is_not_dropped_from_the_intent() =>
        Assert.Equal(
            new[] { "Shipping" },
            CityParents(Contract(billingFirst: true, traversal: true), "Customer Destination City"));

    [Fact]
    public void Short_token_is_not_matched_to_any_suffix_of_a_longer_string()
    {
        var source = new SemanticContractLexicalCandidateSource(Contract(billingFirst: true));
        var hits = source.Retrieve(new SemanticLexicalRequest(
            "City", Kinds: [SemanticLexicalCandidateKind.Relationship], Limit: 50));

        Assert.True(hits.All(x => x.Score < .5));
    }

    [Fact]
    public void Duplicate_hits_do_not_hide_a_competing_meaning()
    {
        var model = new SemanticModelBuilder()
            .Entity(Customer, "Customer", e => e
                .Identity(new FieldId(101), "Id")
                .Field(new FieldId(102), "Enabled", typeof(bool))
                .Field(new FieldId(103), "Recent", typeof(bool)))
            .Build();
        var source = new FixedSource(
            Hit("Enabled", 102, .9), Hit("Enabled", 102, .8975), Hit("Recent", 103, .895));

        var decision = new SemanticLexicalResolver(
            model.Freeze().CreateSnapshot(), source, candidateLimit: 1).Ground("active");

        Assert.Equal(GroundingOutcome.RequiresClarification, decision.Outcome);
    }

    private static SemanticContractSnapshot Contract(bool billingFirst, bool traversal = false)
    {
        var builder = new SemanticModelBuilder()
            .Entity(Customer, "Customer", e =>
            {
                e.Identity(new FieldId(101), "Id");
                foreach (var id in billingFirst ? new[] { Billing, Shipping } : new[] { Shipping, Billing })
                    e.Relationship(id, id == Billing ? "Billing" : "Shipping", Address, RelationshipCardinality.One);
            })
            .Entity(Address, "Address", e => e
                .Identity(new FieldId(201), "Id")
                .Field(new FieldId(202), "City", typeof(string)));

        if (traversal)
            builder.Traversal(Customer, "Destination", Shipping);

        return builder.Build().Freeze().CreateSnapshot();
    }

    private static SemanticLexicalResolver Resolver(SemanticContractSnapshot contract) =>
        new(contract, new SemanticContractLexicalCandidateSource(contract));

    private static string[] CityParents(SemanticContractSnapshot contract, string expression) =>
        new SemanticLexicalReadIntentGrounder(contract, Resolver(contract))
            .Ground(expression)
            .Selections
            .Where(x => x.EffectiveChildren.Any(y => y.Field == "City"))
            .Select(x => x.Relationship!)
            .ToArray();

    private static SemanticLexicalCandidate Hit(string name, ulong fieldId, double score) =>
        new("active", SemanticLexicalCandidateKind.Field, name, score,
            EntityId: Customer, FieldId: new FieldId(fieldId));

    private sealed class FixedSource(params SemanticLexicalCandidate[] hits) : ISemanticLexicalCandidateSource
    {
        public IReadOnlyList<SemanticLexicalCandidate> Retrieve(SemanticLexicalRequest request) =>
            hits.Take(request.Limit).ToArray();
    }
}
