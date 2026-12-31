using Foundgine.Core.Abstractions;

namespace Foundgine.Core.Semantic.Query;

/// <summary>
/// Row rule for the rows reached through one relationship by a filter or an aggregate ordering.
/// Written by the semantic authorizer; a <c>null</c> predicate records that the relationship was
/// checked and its rows are unrestricted. Providers must apply it inside the related-row query.
/// </summary>
public sealed record RelatedRowAuthorization(RelationshipId Relationship, AuthorizationPredicate? Predicate);
