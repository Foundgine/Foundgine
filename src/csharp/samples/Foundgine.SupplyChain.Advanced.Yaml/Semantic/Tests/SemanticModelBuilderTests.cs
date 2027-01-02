using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

/// <summary>
/// Covers the model-independent semantic builder API independently of the
/// Supply Chain sample's fluent configuration.
/// </summary>
public sealed class SemanticModelBuilderTests
{
    [Fact]
    public void Untyped_semantic_entities_are_first_class_and_do_not_require_a_clr_model()
    {
        var entityId = EntityId.Create("IntentOnly");
        var fieldId = FieldId.Create("IntentOnly", "ExternalId");

        var model = new SemanticModelBuilder()
            .Entity(entityId, "IntentOnly", e => e
                .Identity(fieldId, "ExternalId")
                .Field(fieldId, "ExternalId", typeof(string))
                .Alias("intent-only"))
            .Build();

        var entity = model.Get(entityId);
        Assert.Null(entity.ModelType);
        Assert.Equal("ExternalId", entity.Identity.Name);
        Assert.Contains(entity.EffectiveAliases, a => a.Name == "intent-only");
    }
}
