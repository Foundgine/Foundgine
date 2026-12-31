using Foundgine.Core.Abstractions;

namespace Foundgine.Core.Semantic.Query;

/// <summary>
/// Row rules for one mutation operation, written by the mutation authorizer. <see cref="Target"/> limits the rows
/// the operation may change; <see cref="Related"/> limits the rows its filter may read through relationships; <see cref="Values"/> must hold for the values a create, upsert or update writes.
/// </summary>
public sealed record MutationRowRules(
    AuthorizationPredicate? Target,
    IReadOnlyList<RelatedRowAuthorization> Related,
    AuthorizationPredicate? Values = null)
{
    public bool Restricts => Target is not null || Values is not null || Related.Any(x => x.Predicate is not null);
}
