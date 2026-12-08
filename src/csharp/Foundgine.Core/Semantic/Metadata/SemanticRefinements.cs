namespace Foundgine.Core.Semantic.Metadata;

/// <summary>Constraints, capabilities and nullability configured for one field with <c>Semantic&lt;T&gt;(s =&gt; s.Property(...))</c>.</summary>
public sealed record SemanticFieldRefinement(
    string Entity,
    string Field,
    SemanticFieldCapabilities? Capabilities,
    IReadOnlyList<SemanticConstraint> Constraints,
    bool Required = false);

/// <summary>A logical traversal configured with <c>FoundgineModelBuilder.Traversal(...)</c>.</summary>
public sealed record SemanticTraversalDeclaration(string Source, string Name, IReadOnlyList<string> Path);
