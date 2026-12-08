namespace Foundgine.Core.Semantic.Metadata;

/// <summary>
/// Read-only catalog view used when a semantic model is discovered from
/// structural metadata. It extends the provider contract with model-wide
/// enumeration without coupling semantics to a concrete registry.
/// </summary>
public interface IMetadataCatalog : IMetadataProvider
{
    IEnumerable<EntityMetadata> Entities { get; }

    IEnumerable<RelationshipMetadata> Relationships { get; }

    /// <summary>
    /// Hand-authored semantic declarations (aliases, constraints, capabilities, typed relationships) that travel with the
    /// structural metadata and are applied by <c>FromMetadata()</c>. Empty for catalogs that carry none.
    /// </summary>
    IReadOnlyList<SemanticModel> SemanticOverlays => [];

    /// <summary>Field constraints and capabilities from the semantic configuration, applied by <c>FromMetadata()</c>.</summary>
    IReadOnlyList<SemanticFieldRefinement> FieldRefinements => [];

    /// <summary>Configured logical traversals, applied by <c>FromMetadata()</c> after everything else.</summary>
    IReadOnlyList<SemanticTraversalDeclaration> Traversals => [];
}
