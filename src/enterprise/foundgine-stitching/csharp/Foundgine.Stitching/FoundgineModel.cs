namespace Foundgine.Stitching;

/// <summary>
/// The single registration point for one Foundgine model, as in the reference's <c>FoundgineModel</c>. The type parameter
/// is the only addition and says which kind of configuration this is:
/// <code>
/// public sealed class OrderToCash : FoundgineModel&lt;StitchingConfiguration&gt;
/// {
///     public override void Configure(FoundgineModelRegistrar&lt;StitchingConfiguration&gt; model) { ... }
/// }
/// </code>
/// </summary>
public abstract class FoundgineModel<TConfiguration> where TConfiguration : IFoundgineConfigurationKind
{
    public abstract void Configure(FoundgineModelRegistrar<TConfiguration> model);

    internal StitchingContext Collect()
    {
        var context = new StitchingContext();
        Configure(new FoundgineModelRegistrar<TConfiguration>(context));
        return context;
    }
}

/// <summary>
/// What a model's <c>Configure</c> registers on: the counterpart of the reference's <c>FoundgineModelBuilder</c>, which cannot
/// be made generic because <c>FoundgineModelBuilder&lt;TModel&gt;</c> is already the per-entity builder (Java names this object
/// <c>FoundgineModelRegistrar</c> for the same reason). Declarations are extension methods constrained to one kind
/// (<see cref="FoundgineStitchingExtensions"/>), so a declaration of another kind does not compile.
/// </summary>
public sealed class FoundgineModelRegistrar<TConfiguration> where TConfiguration : IFoundgineConfigurationKind
{
    internal FoundgineModelRegistrar(StitchingContext context) => Context = context;

    internal StitchingContext Context { get; }
}
