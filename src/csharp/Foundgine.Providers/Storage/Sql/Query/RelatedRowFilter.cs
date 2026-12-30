using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Query;

namespace Foundgine.Providers.Storage.Sql.Query;

/// <summary>Applies the authorizer's row rules inside related-row subqueries.</summary>
internal sealed class RelatedRowFilter
{
    private readonly IReadOnlyList<RelatedRowAuthorization>? _rules;
    private readonly bool _required;

    private RelatedRowFilter(IReadOnlyList<RelatedRowAuthorization>? rules, bool required)
    {
        _rules = rules;
        _required = required;
    }

    /// <summary>For callers that do not carry row rules.</summary>
    public static RelatedRowFilter None { get; } = new(null, false);

    /// <param name="options">The root query options.</param>
    /// <param name="rowSecured">
    /// Whether any node of the plan carries a row rule. When true, or when the options were
    /// authorized, a subquery without a recorded rule is refused.
    /// </param>
    public static RelatedRowFilter Of(SemanticQueryOptions? options, bool rowSecured) =>
        new(options?.RelatedAuthorization, rowSecured || options?.RelatedAuthorization is not null);

    /// <summary>Rules of an authorized mutation: every related read must have one.</summary>
    public static RelatedRowFilter Of(MutationRowRules? rules) =>
        rules is null ? None : new(rules.Related, true);

    /// <summary>Returns <c>""</c> or <c>" AND (rule)"</c> for the related rows aliased <paramref name="alias"/>.</summary>
    public string Condition(
        RelationshipId relationship,
        EntityMetadata target,
        string alias,
        ICollection<SqlParameterBinding> parameters)
    {
        foreach (var rule in _rules ?? [])
        {
            if (rule.Relationship != relationship) continue;
            return rule.Predicate is null
                ? ""
                : $" AND ({SqlAuthorizationWriter.Write(rule.Predicate, target, alias, parameters)})";
        }

        if (_required)
            throw new InvalidOperationException(
                $"Relationship '{relationship}' is used by a filter or ordering without an authorization rule; " +
                "authorize the operation against the semantic contract.");
        return "";
    }
}
