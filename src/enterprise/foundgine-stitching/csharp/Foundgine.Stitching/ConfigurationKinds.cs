namespace Foundgine.Stitching;

/// <summary>
/// The kind of a Foundgine configuration. A model is declared for exactly one kind, and only that kind's declarations
/// type-check. The type parameter of <see cref="FoundgineModel{TConfiguration}"/> is the only thing that tells the two
/// kinds apart; the call chains (<c>Semantic</c>, <c>Connection</c>, <c>HasRelationship</c>, ...) are the reference's.
/// </summary>
public interface IFoundgineConfigurationKind
{
}

/// <summary>
/// The normal execution configuration: semantic, persistence, mapping and authorization of one domain. This is the kind
/// of the reference's existing non-generic <c>FoundgineModel</c>; the stitching library declares nothing for it.
/// </summary>
public sealed class ExecutionConfiguration : IFoundgineConfigurationKind
{
    private ExecutionConfiguration()
    {
    }
}

/// <summary>A stitching configuration: domains, the links between their entities, and the concepts read across them.</summary>
public sealed class StitchingConfiguration : IFoundgineConfigurationKind
{
    private StitchingConfiguration()
    {
    }
}

/// <summary>How a linked fragment takes its key from the parent fragment's rows.</summary>
public enum FragmentBind
{
    /// <summary>The parent must return exactly one row.</summary>
    Single,

    /// <summary>The first parent row.</summary>
    First,

    /// <summary>Every parent row (an IN list).</summary>
    Map
}
