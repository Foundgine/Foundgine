using System.Linq.Expressions;

namespace Foundgine.Stitching;

/// <summary>
/// Same entry point as the reference's connection builder. Entities may belong to different domains: a connection between
/// two domains is a link of the composition.
/// </summary>
public sealed class FoundgineConnectionBuilder
{
    private readonly StitchingContext _context;

    internal FoundgineConnectionBuilder(StitchingContext context) => _context = context;

    /// <summary>
    /// Configures the relationship between two entities. The reference takes an optional navigation member here to tell
    /// apart two relationships between the same models; contract types have no navigations, so a stitching link is
    /// identified by its <paramref name="name"/> (the reference's Java <c>hasRelationship(source, target, String)</c> form),
    /// which concept fragments refer to.
    /// </summary>
    public FoundgineRelationshipConnectionBuilder<TSource, TTarget> HasRelationship<TSource, TTarget>(string name)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        var definition = new LinkDefinition(name.Trim(), typeof(TSource), typeof(TTarget));
        _context.Links.Add(definition);
        return new FoundgineRelationshipConnectionBuilder<TSource, TTarget>(definition);
    }
}

public sealed class FoundgineRelationshipConnectionBuilder<TSource, TTarget>
{
    private readonly LinkDefinition _definition;

    internal FoundgineRelationshipConnectionBuilder(LinkDefinition definition) => _definition = definition;

    /// <summary>The storage types backing the source and target models (for a contract type, the contract types themselves).</summary>
    public FoundgineStorageConnectionBuilder<TSourceEntity, TTargetEntity> Using<TSourceEntity, TTargetEntity>()
    {
        _definition.SourceEntity = typeof(TSourceEntity);
        _definition.TargetEntity = typeof(TTargetEntity);
        return new FoundgineStorageConnectionBuilder<TSourceEntity, TTargetEntity>(_definition);
    }
}

public sealed class FoundgineStorageConnectionBuilder<TSourceEntity, TTargetEntity>
{
    private readonly LinkDefinition _definition;

    internal FoundgineStorageConnectionBuilder(LinkDefinition definition) => _definition = definition;

    /// <summary>The foreign key lives on the target type (the usual one-to-many shape: Customer 1 - * Order).</summary>
    public FoundgineReferenceBuilder<TSourceEntity> HasForeignKey(Expression<Func<TTargetEntity, object?>> foreignKey)
    {
        _definition.ForeignKeyOnTarget = true;
        _definition.ForeignKey = ConfigurationExpression.Member(foreignKey);
        return new FoundgineReferenceBuilder<TSourceEntity>(_definition);
    }

    /// <summary>The foreign key lives on the source type (for example Order.CustomerId when the source is Order).</summary>
    public FoundgineReferenceBuilder<TTargetEntity> HasForeignKeyOnSource(Expression<Func<TSourceEntity, object?>> foreignKey)
    {
        _definition.ForeignKeyOnTarget = false;
        _definition.ForeignKey = ConfigurationExpression.Member(foreignKey);
        return new FoundgineReferenceBuilder<TTargetEntity>(_definition);
    }
}

public sealed class FoundgineReferenceBuilder<TPrincipal>
{
    private readonly LinkDefinition _definition;

    internal FoundgineReferenceBuilder(LinkDefinition definition) => _definition = definition;

    /// <summary>The key on the principal type that the foreign key points at.</summary>
    public void References(Expression<Func<TPrincipal, object?>> principalKey) =>
        _definition.References = ConfigurationExpression.Member(principalKey);
}
