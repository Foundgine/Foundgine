using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Core.Semantic.Configuration;

/// <summary>
/// A single unit of Foundgine configuration: a semantic model, a persistence model,
/// an entity map or a connection. Implemented by the abstract
/// <c>Foundgine*Configuration</c> base classes; applications derive from those
/// rather than implementing this directly.
/// </summary>
public interface IFoundgineConfiguration
{
    void Apply(FoundgineConfigurationContext context);
}

/// <summary>Configuration contributed by a layer above Core and validated by <see cref="FoundgineModel.Build"/>.</summary>
internal interface IFoundgineConfigurationFeature
{
    void Validate(FoundgineConfigurationContext context);
}

/// <summary>Collects configuration state. Opaque to applications; created by <see cref="FoundgineModel"/>.</summary>
public sealed class FoundgineConfigurationContext
{
    internal FoundgineConfigurationContext()
    {
    }

    internal Dictionary<Type, ModelDefinition> Models { get; } = new();
    internal Dictionary<Type, PersistenceDefinition> Persistence { get; } = new();
    internal List<EntityMapDefinition> Maps { get; } = [];
    internal List<ConnectionDefinition> Connections { get; } = [];
    internal List<ModelConnectionDefinition> ModelConnections { get; } = [];
    internal List<Foundgine.Core.Mapping.MappingModel> Mappings { get; } = [];
    internal List<IntegrationMetadata> IntegrationMetadata { get; } = [];

    /// <summary>Hand-authored semantic declarations; applied in order to one <see cref="SemanticModelBuilder"/> by <c>Build()</c>.
    /// Deferred so the semantic entity name can honour a <c>ToEntity(...)</c> declared anywhere in the model.</summary>
    internal List<Action<SemanticModelBuilder, FoundgineConfigurationContext>> SemanticOverlays { get; } = [];

    internal List<SemanticTraversalDeclaration> Traversals { get; } = [];

    /// <summary>Set by <see cref="FoundgineModelBuilder.Strict"/>; makes <c>Build()</c> reject implicit configuration.</summary>
    internal bool IsStrict { get; set; }
    internal FoundgineStrictRules StrictRules { get; set; }

    // Extension slot for layers above Core (for example Runtime authorization). Core never interprets the contents.
    private readonly Dictionary<Type, IFoundgineConfigurationFeature> _features = new();

    internal TFeature? Feature<TFeature>() where TFeature : class, IFoundgineConfigurationFeature =>
        _features.TryGetValue(typeof(TFeature), out var feature) ? (TFeature)feature : null;

    internal void SetFeature<TFeature>(TFeature feature) where TFeature : class, IFoundgineConfigurationFeature =>
        _features[typeof(TFeature)] = feature;

    internal void ValidateFeatures()
    {
        foreach (var feature in _features.Values) feature.Validate(this);
    }

    internal ModelDefinition AddModel(Type modelType)
    {
        var definition = new ModelDefinition(modelType);
        if (!Models.TryAdd(modelType, definition))
            throw new InvalidOperationException($"Semantic model '{modelType.Name}' is configured more than once.");
        return definition;
    }

    internal PersistenceDefinition AddPersistence(Type entityType)
    {
        var definition = new PersistenceDefinition(entityType);
        if (!Persistence.TryAdd(entityType, definition))
            throw new InvalidOperationException(
                $"Persistence model '{entityType.Name}' is configured more than once.");
        return definition;
    }

    internal EntityMapDefinition AddMap(Type modelType, Type entityType)
    {
        if (Maps.Exists(m => m.ModelType == modelType))
            throw new InvalidOperationException($"Model '{modelType.Name}' already has an entity map.");
        if (Maps.Exists(m => m.EntityType == entityType))
            throw new InvalidOperationException(
                $"Persistence model '{entityType.Name}' is already mapped from another semantic model.");

        var definition = new EntityMapDefinition(modelType, entityType);
        Maps.Add(definition);
        return definition;
    }

    internal ModelConnectionDefinition AddModelConnection(Type modelType, Type entityType, string member)
    {
        var definition = new ModelConnectionDefinition(modelType, entityType, member);
        ModelConnections.Add(definition);
        return definition;
    }

    internal ConnectionDefinition AddConnection(Type sourceModel, Type targetModel, string? navigation)
    {
        var definition = new ConnectionDefinition(sourceModel, targetModel, navigation);
        Connections.Add(definition);
        return definition;
    }
}

/// <summary>Optional rules that <see cref="FoundgineModelBuilder.Strict"/> can add to its four core rules.</summary>
[Flags]
public enum FoundgineStrictRules
{
    None = 0,

    /// <summary>Every public value-typed or string member of a mapped model must be mapped or listed in <c>Ignore(...)</c>.</summary>
    UnmappedMembers = 1,

    /// <summary>A column declared in the persistence configuration must be mapped by the entity map or used by a connection.</summary>
    UnusedColumns = 2,

    /// <summary>A storage member the map or a connection uses must be declared in the persistence configuration (<c>Property</c>, <c>HasKey</c> or <c>HasIndex</c>).</summary>
    ImplicitColumns = 4,

    All = UnmappedMembers | UnusedColumns | ImplicitColumns
}

/// <summary>Registers configurations on a <see cref="FoundgineModel"/>.</summary>
public sealed class FoundgineModelBuilder
{
    private readonly FoundgineConfigurationContext _context;

    internal FoundgineModelBuilder(FoundgineConfigurationContext context) => _context = context;

    internal FoundgineConfigurationContext Context => _context;

    /// <summary>
    /// Adds Domain -> Persistence mappings (one domain type to several tables, several domain types over one table,
    /// flattening, inheritance, many-to-many, ...). Independent of <c>FoundgineEntityMap</c>; both can be used in one model
    /// as long as they do not map the same domain type. Validated, including tenant/owner reachability, by <c>Build()</c>.
    /// </summary>
    public FoundgineModelBuilder UseMappings(Foundgine.Core.Mapping.MappingModel mappings)
    {
        ArgumentNullException.ThrowIfNull(mappings);
        _context.Mappings.Add(mappings);
        return this;
    }

    /// <summary>
    /// Declares a logical traversal over relationships of this model, addressed by semantic name, for example
    /// <c>Traversal("Product", "shipments", "purchaseOrderLines", "purchaseOrder", "shipments")</c>.
    /// Applied by <c>FromMetadata()</c> after discovery, in declaration order.
    /// </summary>
    public FoundgineModelBuilder Traversal(string sourceEntityName, string name, params string[] relationshipPath)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(sourceEntityName);
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        ArgumentNullException.ThrowIfNull(relationshipPath);
        if (relationshipPath.Length == 0)
            throw new ArgumentException("A semantic traversal must contain at least one relationship.", nameof(relationshipPath));
        _context.Traversals.Add(new SemanticTraversalDeclaration(sourceEntityName, name, relationshipPath.ToArray()));
        return this;
    }

    /// <summary>
    /// Opts this model into strict validation. <c>Build()</c> then also rejects what the lenient mode fills in silently:
    /// a mapped model or storage type with no explicit <c>Semantic&lt;T&gt;</c> / <c>Persistence&lt;T&gt;</c> configuration,
    /// a storage key that is not declared with <c>HasKey</c> (the <c>Id</c> naming convention is not enough), a semantic
    /// model with no entity map, and a persistence configuration that nothing maps or connects to. Every violation is
    /// reported together with the other build problems. Order of calls does not matter.
    /// <para><paramref name="also"/> adds the stricter, noisier rules of <see cref="FoundgineStrictRules"/>.</para>
    /// </summary>
    public FoundgineModelBuilder Strict(FoundgineStrictRules also = FoundgineStrictRules.None)
    {
        _context.IsStrict = true;
        _context.StrictRules |= also;
        return this;
    }

    /// <summary>Applies a configuration class that has a public parameterless constructor.</summary>
    public FoundgineModelBuilder Configure<TConfiguration>()
        where TConfiguration : IFoundgineConfiguration, new() =>
        Configure(new TConfiguration());

    /// <summary>Applies an already constructed configuration (for example one that needs constructor arguments).</summary>
    public FoundgineModelBuilder Configure(IFoundgineConfiguration configuration)
    {
        ArgumentNullException.ThrowIfNull(configuration);
        configuration.Apply(_context);
        return this;
    }

    /// <summary>
    /// Configures the semantic side of one model inline, without a configuration class. Same as a
    /// <see cref="FoundgineModelConfiguration{TModel}"/> with this body. A model that needs nothing beyond its
    /// type name needs no registration at all once it has an entity map.
    /// </summary>
    public FoundgineModelBuilder Semantic<TModel>(Action<FoundgineModelBuilder<TModel>> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        configure(new FoundgineModelBuilder<TModel>(_context.AddModel(typeof(TModel))));
        return this;
    }

    /// <summary>
    /// Configures the persistence side of one storage type inline, without a configuration class. Same as a
    /// <see cref="FoundginePersistenceConfiguration{TEntity}"/> with this body.
    /// </summary>
    public FoundgineModelBuilder Persistence<TEntity>(Action<FoundginePersistenceBuilder<TEntity>> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        configure(new FoundginePersistenceBuilder<TEntity>(_context.AddPersistence(typeof(TEntity))));
        return this;
    }

    /// <summary>
    /// Maps a type that is both the semantic model and the storage type onto itself by convention (same as
    /// <c>Configure&lt;FoundgineIdentityEntityMap&lt;T&gt;&gt;()</c>). Reflection-free at the call site, so it is the
    /// form to use where the model must be trimmed or AOT-compiled.
    /// </summary>
    public FoundgineModelBuilder IdentityMap<[System.Diagnostics.CodeAnalysis.DynamicallyAccessedMembers(
        System.Diagnostics.CodeAnalysis.DynamicallyAccessedMemberTypes.PublicProperties)] T>() =>
        Configure(new FoundgineIdentityEntityMap<T>());

    /// <summary>
    /// <see cref="IdentityMap{T}()"/> plus a hand-authored semantic overlay for the same type, in one registration. The body
    /// is the typed <see cref="SemanticEntityBuilder{TModel}"/> (aliases, field aliases, constraints, capabilities and
    /// strongly typed relationships). Same as <c>IdentityMap&lt;T&gt;().SemanticOverlay&lt;T&gt;(semantic)</c>.
    /// </summary>
    public FoundgineModelBuilder IdentityMap<[System.Diagnostics.CodeAnalysis.DynamicallyAccessedMembers(
        System.Diagnostics.CodeAnalysis.DynamicallyAccessedMemberTypes.PublicProperties)] T>(
        Action<SemanticEntityBuilder<T>> semantic, string? entityName = null) =>
        IdentityMap<T>().SemanticOverlay(semantic, entityName);

    /// <summary>
    /// Declares the hand-authored semantic overlay of one entity inline. The structure (entities, fields, identities and
    /// direct relationships) still comes from the model and persistence configuration; the overlay adds application meaning
    /// on top and is applied by <c>FromMetadata()</c>, matching entities by semantic name. Property selectors in the body
    /// target <typeparamref name="TModel"/>. A relationship must target an entity declared by another
    /// <c>SemanticOverlay</c> in the same model (use <c>EntityId.Create("Name")</c> for the target).
    /// </summary>
    /// <param name="configure">Typed semantic body for the entity.</param>
    /// <param name="entityName">Semantic entity name. Defaults to the name given to the model with <c>ToEntity(...)</c>, else the type name.</param>
    public FoundgineModelBuilder SemanticOverlay<TModel>(Action<SemanticEntityBuilder<TModel>> configure, string? entityName = null)
    {
        ArgumentNullException.ThrowIfNull(configure);
        if (entityName is not null) ArgumentException.ThrowIfNullOrWhiteSpace(entityName);

        _context.SemanticOverlays.Add((overlay, context) =>
        {
            var name = entityName
                       ?? (context.Models.TryGetValue(typeof(TModel), out var model) ? model.EntityName : null)
                       ?? typeof(TModel).Name;
            try { overlay.Entity<TModel>(EntityId.Create(name), name, configure); }
            catch (InvalidOperationException ex) when (ex.Message.Contains("already registered", StringComparison.Ordinal))
            {
                throw new InvalidOperationException($"Semantic overlay for entity '{name}' is declared more than once.", ex);
            }
        });
        return this;
    }

    /// <summary>
    /// Declares several hand-authored semantic entities in one body, for overlays that are easier to read together (or that
    /// need ids and traversals directly). Equivalent to repeating <see cref="SemanticOverlay{TModel}"/>.
    /// </summary>
    public FoundgineModelBuilder SemanticOverlay(Action<SemanticModelBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        _context.SemanticOverlays.Add((overlay, _) => configure(overlay));
        return this;
    }

    /// <summary>Registers provider-neutral integration metadata (for example compiled from YAML) with the model registry.</summary>
    public FoundgineModelBuilder RegisterIntegrationMetadata(IntegrationMetadata metadata)
    {
        ArgumentNullException.ThrowIfNull(metadata);
        _context.IntegrationMetadata.Add(metadata);
        return this;
    }

    /// <summary>
    /// Applies <see cref="IdentityMap{T}()"/> to each listed type, replacing one registration line per entity.
    /// Builds the generic map at run time, so it is not trim- or AOT-safe; prefer <see cref="IdentityMap{T}()"/>
    /// in those hosts.
    /// </summary>
    [System.Diagnostics.CodeAnalysis.RequiresUnreferencedCode(
        "Builds FoundgineIdentityEntityMap<T> for each type and reads its public properties by reflection.")]
    [System.Diagnostics.CodeAnalysis.RequiresDynamicCode(
        "Constructs a generic type over each supplied type at run time.")]
    public FoundgineModelBuilder IdentityMaps(params Type[] types)
    {
        ArgumentNullException.ThrowIfNull(types);
        foreach (var type in types)
        {
            ArgumentNullException.ThrowIfNull(type);
            var map = (IFoundgineConfiguration)Activator.CreateInstance(
                typeof(FoundgineIdentityEntityMap<>).MakeGenericType(type))!;
            Configure(map);
        }
        return this;
    }

    /// <summary>
    /// Configures the foreign keys that realise semantic relationships inline, without a
    /// <see cref="FoundgineConnectionConfiguration"/> class. Same as a connection configuration with this body.
    /// </summary>
    public FoundgineModelBuilder Connection(Action<FoundgineConnectionBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        configure(new FoundgineConnectionBuilder(_context));
        return this;
    }
}

/// <summary>
/// The single registration point for an application's Foundgine model. Derive from it
/// and list every semantic, persistence, mapping and connection configuration.
/// <see cref="Build"/> validates the whole set and produces the same
/// <see cref="MetadataRegistry"/> that the attribute-based generator emits, so both
/// styles feed the same planner and providers.
/// </summary>
public abstract class FoundgineModel
{
    public abstract void Configure(FoundgineModelBuilder model);

    /// <summary>Validates the configuration and returns a new registry. Throws <see cref="InvalidOperationException"/> listing every problem found.</summary>
    public MetadataRegistry Build()
    {
        var registry = new MetadataRegistry();
        var context = Collect();
        context.ValidateFeatures();
        FoundgineModelCompiler.Compile(context, registry);
        Foundgine.Core.Mapping.MappingIntegration.Apply(context.Mappings, registry);
        RegisterSemanticOverlay(context, registry);
        RegisterRefinements(context, registry);
        foreach (var integration in context.IntegrationMetadata) registry.Register(integration);
        return registry;
    }

    private static void RegisterRefinements(FoundgineConfigurationContext context, MetadataRegistry registry)
    {
        foreach (var (type, model) in context.Models)
        foreach (var member in model.FieldConstraints.Keys.Union(model.FieldCapabilities.Keys).Union(model.RequiredFields).Order(StringComparer.Ordinal))
            registry.RegisterFieldRefinement(new SemanticFieldRefinement(
                model.EntityName ?? type.Name,
                member,
                model.FieldCapabilities.TryGetValue(member, out var capabilities) ? capabilities : null,
                model.FieldConstraints.TryGetValue(member, out var constraints) ? constraints.ToArray() : [],
                model.RequiredFields.Contains(member)));
        foreach (var traversal in context.Traversals) registry.RegisterTraversal(traversal);
    }

    /// <summary>
    /// Validates the configuration and adds the result to an existing registry, for
    /// applications that mix fluent configuration with attribute-generated metadata.
    /// Throws if any entity, model or relationship id is already registered, so the
    /// two sources can never silently overwrite each other.
    /// </summary>
    public void BuildInto(MetadataRegistry registry)
    {
        ArgumentNullException.ThrowIfNull(registry);

        var built = Build();
        var conflicts = new List<string>();

        foreach (var entity in built.Entities)
            if (registry.TryGet(entity.EntityId, out _))
                conflicts.Add($"entity '{entity.Name}'");
        foreach (var model in built.Models)
            if (registry.TryGet(model.Id, out _))
                conflicts.Add($"model '{model.Name}'");
        foreach (var relationship in built.Relationships)
            if (registry.TryGet(relationship.Id, out _))
                conflicts.Add($"relationship '{relationship.Name}'");
        foreach (var connection in built.Connections)
            if (registry.TryGet(connection.Id, out _))
                conflicts.Add($"connection '{connection.Name}'");
        foreach (var authorization in built.Authorizations)
            if (registry.Authorizations.Any(a => a.Id == authorization.Id))
                conflicts.Add($"authorization '{authorization.Name}'");
        foreach (var conversion in built.Conversions)
            if (registry.FindConversion(conversion.SourceType, conversion.TargetType) is not null)
                conflicts.Add($"conversion {conversion.SourceType.Name} -> {conversion.TargetType.Name}");
        foreach (var integration in built.IntegrationMetadatas)
            if (registry.TryGetIntegrationMetadata(integration.DomainName, integration.DomainVersion, out _))
                conflicts.Add($"integration '{integration.DomainName}' version '{integration.DomainVersion}'");

        if (conflicts.Count > 0)
            throw new InvalidOperationException(
                "Fluent Foundgine configuration conflicts with metadata already in the registry: " +
                string.Join(", ", conflicts) + ".");

        foreach (var entity in built.Entities) registry.Register(entity);
        foreach (var model in built.Models) registry.Register(model);
        foreach (var relationship in built.Relationships) registry.Register(relationship);
        foreach (var conversion in built.Conversions) registry.Register(conversion);
        foreach (var connection in built.Connections) registry.Register(connection);
        foreach (var authorization in built.Authorizations) registry.Register(authorization);
        foreach (var overlay in built.SemanticOverlays) registry.RegisterSemanticOverlay(overlay);
        foreach (var refinement in built.FieldRefinements) registry.RegisterFieldRefinement(refinement);
        foreach (var traversal in built.Traversals) registry.RegisterTraversal(traversal);
        foreach (var integration in built.IntegrationMetadatas) registry.Register(integration);
    }

    private static void RegisterSemanticOverlay(FoundgineConfigurationContext context, MetadataRegistry registry)
    {
        if (context.SemanticOverlays.Count == 0) return;

        var overlay = new SemanticModelBuilder();
        foreach (var declare in context.SemanticOverlays) declare(overlay, context);
        registry.RegisterSemanticOverlay(overlay.Build());
    }

    internal FoundgineConfigurationContext Collect()
    {
        var context = new FoundgineConfigurationContext();
        Configure(new FoundgineModelBuilder(context));
        return context;
    }
}
