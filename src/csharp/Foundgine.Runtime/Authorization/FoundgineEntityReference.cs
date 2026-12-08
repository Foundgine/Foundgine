using System.Linq.Expressions;
using Foundgine.Core.Abstractions;

namespace Foundgine.Runtime.Authorization;

/// <summary>
/// Marks a <c>FoundgineModel</c> for which the source generator emits the semantic model class, the policy factory
/// and typed navigation over entities, fields and relationships.
/// </summary>
[AttributeUsage(AttributeTargets.Class, Inherited = false)]
public sealed class FoundgineGeneratedFacadeAttribute : Attribute;

/// <summary>
/// A typed handle on one semantic entity. Converts to <see cref="EntityId"/>, and resolves fields and relationships
/// from a member lambda, so authorization code and tests never repeat names as strings.
/// </summary>
public class FoundgineEntityReference<TModel>
{
    private readonly IReadOnlyDictionary<string, string> _relationships;

    /// <param name="name">Semantic entity name.</param>
    /// <param name="relationships">CLR navigation member to semantic relationship name.</param>
    public FoundgineEntityReference(string name, IReadOnlyDictionary<string, string> relationships)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        ArgumentNullException.ThrowIfNull(relationships);
        Name = name;
        _relationships = relationships;
    }

    public string Name { get; }

    public EntityId Id => EntityId.Create(Name);

    public static implicit operator EntityId(FoundgineEntityReference<TModel> reference) => reference.Id;

    /// <summary>The id of a field, for example <c>Field(x =&gt; x.RiskScore)</c>.</summary>
    public FieldId Field<TValue>(Expression<Func<TModel, TValue>> member)
    {
        var name = MemberName(member);
        return _relationships.ContainsKey(name)
            ? throw new ArgumentException($"{Name}.{name} is a relationship; use Relationship(...).", nameof(member))
            : FieldId.Create(Name, name);
    }

    /// <summary>The id of a relationship, for example <c>Relationship(x =&gt; x.Incidents)</c>.</summary>
    public RelationshipId Relationship<TValue>(Expression<Func<TModel, TValue>> member)
    {
        var name = MemberName(member);
        return _relationships.TryGetValue(name, out var semantic)
            ? RelationshipId.Create(Name, semantic)
            : throw new ArgumentException($"{Name}.{name} is not a configured relationship.", nameof(member));
    }

    private static string MemberName<TValue>(Expression<Func<TModel, TValue>> member)
    {
        ArgumentNullException.ThrowIfNull(member);
        var body = member.Body is UnaryExpression { NodeType: ExpressionType.Convert } unary ? unary.Operand : member.Body;
        return body is MemberExpression { Expression: ParameterExpression } access
            ? access.Member.Name
            : throw new ArgumentException("Select a single member, for example x => x.Name.", nameof(member));
    }
}
