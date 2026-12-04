using System.Linq.Expressions;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization.Generation;

namespace Foundgine.Runtime.Authorization;

/// <summary>
/// Field-level selection for one role on one entity. The starting state is <see cref="IncludeAll"/>.
/// Calls apply in order. It restricts both reading and writing scalar fields; relationships are declared separately.
/// </summary>
public sealed class FoundgineFieldSelectionBuilder<TEntity>
{
    internal FoundgineFieldSelectionBuilder(AuthorizationFieldSelectionIr? current) =>
        Selection = current ?? AuthorizationFieldSelectionIr.All;

    internal AuthorizationFieldSelectionIr Selection { get; private set; }

    /// <summary>Includes every field (the default) and discards earlier include/exclude calls.</summary>
    public FoundgineFieldSelectionBuilder<TEntity> IncludeAll()
    {
        Selection = AuthorizationFieldSelectionIr.All;
        return this;
    }

    /// <summary>Excludes every field. Follow with <see cref="Include"/> to build an allow-list.</summary>
    public FoundgineFieldSelectionBuilder<TEntity> ExcludeAll()
    {
        Selection = AuthorizationFieldSelectionIr.None;
        return this;
    }

    /// <summary>Includes the given fields, after <see cref="ExcludeAll"/> or <see cref="Exclude"/>.</summary>
    /// <exception cref="InvalidOperationException">Every field is already included, so the call would not restrict anything.</exception>
    public FoundgineFieldSelectionBuilder<TEntity> Include(params Expression<Func<TEntity, object?>>[] fields)
    {
        Selection = Selection.Include(Names(fields));
        return this;
    }

    /// <summary>Excludes the given fields.</summary>
    public FoundgineFieldSelectionBuilder<TEntity> Exclude(params Expression<Func<TEntity, object?>>[] fields)
    {
        Selection = Selection.Exclude(Names(fields));
        return this;
    }

    private static string[] Names(Expression<Func<TEntity, object?>>[] fields)
    {
        ArgumentNullException.ThrowIfNull(fields);
        if (fields.Length == 0) throw new ArgumentException("Name at least one field.", nameof(fields));
        return fields.SelectMany(field => ConfigurationExpression.Members(field)).Select(member => member.Name).ToArray();
    }
}
