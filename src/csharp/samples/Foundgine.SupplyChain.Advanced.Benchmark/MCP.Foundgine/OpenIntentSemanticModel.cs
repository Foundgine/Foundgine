using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.SupplyChain.Advanced.OpenIntent;

/// <summary>
/// The open-intent semantic model, compiled from the fluent <see cref="OpenIntentModel"/>. Entities, fields,
/// relationships, aliases and physical columns are all declared there; nothing is generated and no overlay is applied.
/// </summary>
public static class OpenIntentSemanticModel
{
    public static MetadataRegistry Metadata { get; } = new OpenIntentModel().Build();

    public static SemanticModel Model { get; } = Metadata.FromMetadata().Build();
}
