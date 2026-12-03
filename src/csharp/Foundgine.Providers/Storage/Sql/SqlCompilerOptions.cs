namespace Foundgine.Providers.Storage.Sql;

/// <summary>
/// Opt-in behaviour switches for <see cref="SqlCompiler"/>. The defaults preserve the original compiler output.
/// </summary>
public sealed record SqlCompilerOptions
{
    /// <summary>The original behaviour: every child relationship is an INNER JOIN.</summary>
    public static SqlCompilerOptions Default { get; } = new();

    /// <summary>
    /// When true, child relationships are LEFT JOINs, so a parent without children (or whose children are all
    /// filtered out by authorization) still produces a row, with NULL child columns. The result materializer
    /// already skips a child whose identity is NULL, so the parent comes back with an empty child collection.
    /// <para>
    /// A child's authorization predicate is then written into that child's own ON clause instead of WHERE.
    /// A WHERE predicate on the child would turn the LEFT JOIN back into an inner join and drop the parent.
    /// The root node's predicate stays in WHERE.
    /// </para>
    /// <para>
    /// Ordering a cursor-paginated query by a field of a child relationship can now meet NULL values, which cursor
    /// encoding rejects. Leave this off if you use that combination.
    /// </para>
    /// </summary>
    public bool OptionalChildRelationships { get; init; }
}
