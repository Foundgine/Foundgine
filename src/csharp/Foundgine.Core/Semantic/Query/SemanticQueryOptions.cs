namespace Foundgine.Core.Semantic.Query;

/// <summary>
/// Protocol-neutral query controls, including filters, ordering, limits,
/// offsets, and forward cursor pagination.
/// </summary>
public sealed record SemanticQueryOptions(
    SemanticFilterExpression? Filter = null,
    IReadOnlyList<SemanticOrderTerm>? Order = null,
    int? Limit = null,
    int? Offset = null,
    string? After = null)
{
    /// <summary>
    /// Row rules for related rows, set by the semantic authorizer. Caller-supplied values are replaced.
    /// Use <c>with</c> when rewriting options so these rules are kept.
    /// </summary>
    public IReadOnlyList<RelatedRowAuthorization>? RelatedAuthorization { get; init; }

    public IReadOnlyList<SemanticOrderTerm> EffectiveOrder => Order ?? [];

    public bool HasCursor => !string.IsNullOrWhiteSpace(After);
}
