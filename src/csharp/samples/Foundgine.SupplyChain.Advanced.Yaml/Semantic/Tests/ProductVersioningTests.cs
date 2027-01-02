using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.SupplyChain.Advanced.Yaml.Data;
using Foundgine.SupplyChain.Advanced.Yaml.Intent;
using Foundgine.SupplyChain.Advanced.Yaml.Semantics;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

/// <summary>
/// Two versions of the Product contract, each its own built model: the shared structure lives in one method and the
/// per-version overlay differs only in its arguments, so the delta is visible and the fingerprints differ.
/// </summary>
public sealed class ProductVersioningTests
{
    private static SemanticModel Build(int version) => new SupplyChainModel(version).Build().FromMetadata().Build();

    [Fact]
    public void V2_adds_an_alias_and_a_safety_stock_bound_without_changing_the_structure()
    {
        var v1 = Build(1).Entities.Single(e => e.Name == "Product");
        var v2 = Build(2).Entities.Single(e => e.Name == "Product");

        Assert.DoesNotContain(v1.EffectiveAliases, a => a.Name == "Goods");
        Assert.Contains(v2.EffectiveAliases, a => a.Name == "Goods");
        Assert.Equal(v1.Fields.Count, v2.Fields.Count);
        Assert.Null(v1.Fields.Single(f => f.Name == "SafetyStock").EffectiveConstraints.Single(c => c.Kind == SemanticConstraintKind.Range).Maximum);
        Assert.Equal(100_000m, v2.Fields.Single(f => f.Name == "SafetyStock").EffectiveConstraints.Single(c => c.Kind == SemanticConstraintKind.Range).Maximum);
    }

    [Fact]
    public void An_unsupported_version_is_rejected()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new SupplyChainModel(3));
    }

    [Fact]
    public void The_served_application_model_is_version_one_and_both_versions_are_available_from_the_application_model()
    {
        static string Fingerprint(SemanticModel model) => model.Freeze().CreateSnapshot().ContractFingerprint;

        Assert.Equal(Fingerprint(SupplyChainSemanticModel.Build()), Fingerprint(SupplyChainSemanticModel.Build(1)));
        Assert.NotEqual(Fingerprint(SupplyChainSemanticModel.Build(1)), Fingerprint(SupplyChainSemanticModel.Build(2)));
        Assert.Throws<ArgumentOutOfRangeException>(() => SupplyChainSemanticModel.Build(3));
    }

    [Fact]
    public void Each_version_has_its_own_stable_contract_fingerprint()
    {
        var v1 = Build(1).Freeze().CreateSnapshot().ContractFingerprint;
        var v2 = Build(2).Freeze().CreateSnapshot().ContractFingerprint;

        Assert.NotEqual(v1, v2);
        Assert.Equal(v1, Build(1).Freeze().CreateSnapshot().ContractFingerprint);
    }

    [Fact]
    public void The_intent_service_serves_the_requested_version()
    {
        var data = SupplyChainData.Seed();
        var v1 = new SupplyChainIntentService(data);
        var v2 = new SupplyChainIntentService(data, 2);

        Assert.Equal(new SupplyChainIntentService(data, 1).ContractFingerprint, v1.ContractFingerprint);
        Assert.NotEqual(v1.ContractFingerprint, v2.ContractFingerprint);
        Assert.Throws<ArgumentOutOfRangeException>(() => new SupplyChainIntentService(data, 3));
    }
}
