namespace Foundgine.Stitching;

/// <summary>
/// The entities one domain contributes. A domain is a registered Foundgine model of its own (its own task queue and
/// published vocabulary); here it is represented by one contract type per entity the composition refers to.
/// </summary>
public sealed class FoundgineDomainBuilder
{
    private readonly StitchingContext _context;
    private readonly DomainDefinition _domain;

    internal FoundgineDomainBuilder(StitchingContext context, DomainDefinition domain)
    {
        _context = context;
        _domain = domain;
    }

    /// <summary>Declares the contract type of one entity of this domain. Same call as the reference's <c>Semantic&lt;TModel&gt;</c>.</summary>
    public FoundgineDomainBuilder Semantic<TModel>(Action<FoundgineModelBuilder<TModel>> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        configure(new FoundgineModelBuilder<TModel>(_context.AddEntity(_domain, typeof(TModel))));
        return this;
    }
}

/// <summary>The semantic side of one contract type. Only the entity name matters to a composition; the vocabulary owns the rest.</summary>
public sealed class FoundgineModelBuilder<TModel>
{
    private readonly EntityDefinition _definition;

    internal FoundgineModelBuilder(EntityDefinition definition) => _definition = definition;

    /// <summary>Sets the semantic entity name. Defaults to the model type name when omitted.</summary>
    public FoundgineModelBuilder<TModel> ToEntity(string name)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        _definition.EntityName = name.Trim();
        return this;
    }
}
