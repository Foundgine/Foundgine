using Foundgine.Core.Abstractions;

namespace Foundgine.Extensions.GraphQL.HotChocolate;

public sealed record GraphQLResultField(
    FieldId? Field,
    RelationshipId? Relationship,
    string GraphQLName,
    string Alias,
    GraphQLResultShape? Children = null);

public sealed record GraphQLResultShape(
    IReadOnlyList<GraphQLResultField> Fields);

/// <summary>One root field of a batched query: the key it answers under and its independent adaptation.</summary>
public sealed record GraphQLQueryBatchItem(string ResponseKey, GraphQLQueryAdaptation Adaptation);

public sealed record GraphQLQueryAdaptation(
    Foundgine.Core.Semantic.SemanticRequest Request,
    GraphQLResultShape Result);
