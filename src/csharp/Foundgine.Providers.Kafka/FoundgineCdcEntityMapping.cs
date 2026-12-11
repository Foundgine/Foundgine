using System.Text.RegularExpressions;

namespace Foundgine.Providers.Kafka;

internal static partial class FoundgineSyncSql
{
    [GeneratedRegex("^[A-Za-z_][A-Za-z0-9_]{0,62}$")]
    private static partial Regex Identifier();

    public static bool IsSafeIdentifier(string? value) => value is not null && Identifier().IsMatch(value);

    public static string Quote(string identifier) =>
        IsSafeIdentifier(identifier) ? "\"" + identifier + "\"" : throw new ArgumentException($"Unsafe identifier '{identifier}'.");

    public static void RequireIdentifier(string? value, string name)
    {
        if (!IsSafeIdentifier(value)) throw new ArgumentException($"{name} must be a plain SQL identifier (letters, digits, underscore).", name);
    }
}

/// <summary>
/// One replicated entity table. The source table is captured by Debezium; the subscriber applies the change events to
/// <see cref="TargetSchema"/>.<see cref="TargetTable"/> (same column names). Only the listed columns leave the source service.
/// </summary>
/// <param name="ModelName">Foundgine model name (documentation and connector naming only).</param>
/// <param name="Schema">Foundgine schema name (documentation and connector naming only).</param>
/// <param name="Table">Foundgine table name (documentation and connector naming only).</param>
/// <param name="KeyColumn">Foundgine keyColumn name (documentation and connector naming only).</param>
/// <param name="TargetSchema">Foundgine target schema name (documentation and connector naming only).</param>
/// <param name="TargetTable">Foundgine target table name (documentation and connector naming only).</param>
/// <param name="VersionColumn">Monotonic per-row version, bumped on every change (for example the concurrency token). Required: it drives the stale-event guard.</param>
/// <param name="Columns">Replicated columns besides the key, version and tenant columns, which are always included.</param>
/// <param name="TenantColumn">Tenant discriminator column, replicated as data. The subscriber must trust the topic (Kafka ACLs).</param>
public sealed record FoundgineCdcEntityMapping(
    string ModelName,
    string Schema,
    string Table,
    string KeyColumn,
    string VersionColumn,
    IReadOnlyList<string> Columns,
    string? TenantColumn = null,
    string? TargetSchema = null,
    string? TargetTable = null)
{
    public string EffectiveTargetSchema => TargetSchema ?? Schema;
    public string EffectiveTargetTable => TargetTable ?? Table;

    /// <summary>Key, tenant, version, then the mapped columns; distinct, in a stable order.</summary>
    public IReadOnlyList<string> AllColumns
    {
        get
        {
            var list = new List<string> { KeyColumn };
            if (TenantColumn is not null) list.Add(TenantColumn);
            list.Add(VersionColumn);
            list.AddRange(Columns);
            return list.Distinct(StringComparer.Ordinal).ToList();
        }
    }

    /// <summary>Debezium topic name: <c>{topic.prefix}.{schema}.{table}</c>.</summary>
    public string SourceTopic(string topicPrefix) => $"{topicPrefix}.{Schema}.{Table}";

    internal void Validate()
    {
        if (string.IsNullOrWhiteSpace(ModelName)) throw new ArgumentException("ModelName is required.");
        FoundgineSyncSql.RequireIdentifier(Schema, nameof(Schema));
        FoundgineSyncSql.RequireIdentifier(Table, nameof(Table));
        FoundgineSyncSql.RequireIdentifier(KeyColumn, nameof(KeyColumn));
        FoundgineSyncSql.RequireIdentifier(VersionColumn, nameof(VersionColumn));
        if (TenantColumn is not null) FoundgineSyncSql.RequireIdentifier(TenantColumn, nameof(TenantColumn));
        FoundgineSyncSql.RequireIdentifier(EffectiveTargetSchema, nameof(TargetSchema));
        FoundgineSyncSql.RequireIdentifier(EffectiveTargetTable, nameof(TargetTable));
        if (Columns is null) throw new ArgumentException("Columns is required.");
        foreach (var column in Columns) FoundgineSyncSql.RequireIdentifier(column, "Columns");
    }
}
