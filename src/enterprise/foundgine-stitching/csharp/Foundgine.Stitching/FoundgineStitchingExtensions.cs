namespace Foundgine.Stitching;

/// <summary>
/// The declarations of a stitching configuration, as extension methods on the registrar like the reference's layered
/// features (<c>model.Authorization&lt;TActor&gt;(...)</c>). Constrained to <see cref="StitchingConfiguration"/>: calling
/// them from a <c>FoundgineModel&lt;ExecutionConfiguration&gt;</c> does not compile.
/// </summary>
public static class FoundgineStitchingExtensions
{
    /// <summary>Describes the composition; emitted as the contract's note.</summary>
    public static FoundgineModelRegistrar<StitchingConfiguration> Note(
        this FoundgineModelRegistrar<StitchingConfiguration> model, string text)
    {
        ArgumentNullException.ThrowIfNull(model);
        model.Context.Note = text ?? "";
        return model;
    }

    /// <summary>
    /// Registers a domain: its name, the Temporal task queue that serves it, the vocabulary file it publishes, and the
    /// contract type of each entity the composition refers to.
    /// </summary>
    public static FoundgineModelRegistrar<StitchingConfiguration> Domain(
        this FoundgineModelRegistrar<StitchingConfiguration> model,
        string name, string taskQueue, string vocabulary, Action<FoundgineDomainBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(model);
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        ArgumentException.ThrowIfNullOrWhiteSpace(taskQueue);
        ArgumentException.ThrowIfNullOrWhiteSpace(vocabulary);
        ArgumentNullException.ThrowIfNull(configure);
        if (model.Context.Domains.Exists(d => d.Name == name.Trim()))
            throw new InvalidOperationException($"Domain '{name.Trim()}' is registered more than once.");

        var domain = new DomainDefinition(name.Trim(), taskQueue.Trim(), vocabulary.Trim());
        model.Context.Domains.Add(domain);
        configure(new FoundgineDomainBuilder(model.Context, domain));
        return model;
    }

    /// <summary>
    /// Connects entities (possibly of different domains) by the field that realises the relationship: the reference's
    /// <c>Connection</c> call chain, unchanged.
    /// </summary>
    public static FoundgineModelRegistrar<StitchingConfiguration> Connection(
        this FoundgineModelRegistrar<StitchingConfiguration> model, Action<FoundgineConnectionBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(model);
        ArgumentNullException.ThrowIfNull(configure);
        configure(new FoundgineConnectionBuilder(model.Context));
        return model;
    }

    /// <summary>Declares a concept: a named question answered by linked reads across the registered domains.</summary>
    public static FoundgineModelRegistrar<StitchingConfiguration> Concept(
        this FoundgineModelRegistrar<StitchingConfiguration> model, string name, Action<FoundgineConceptBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(model);
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        ArgumentNullException.ThrowIfNull(configure);
        var definition = new ConceptDefinition(name.Trim());
        model.Context.Concepts.Add(definition);
        configure(new FoundgineConceptBuilder(definition));
        return model;
    }

    /// <summary>
    /// Validates the whole declaration and returns the composition. Throws one <see cref="InvalidOperationException"/> listing
    /// every problem found. Declaration order inside the model does not matter, except that it is the order of the output.
    /// </summary>
    public static StitchingModel Build(this FoundgineModel<StitchingConfiguration> model)
    {
        ArgumentNullException.ThrowIfNull(model);
        return StitchingCompiler.Compile(model.Collect());
    }
}
