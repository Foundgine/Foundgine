using System.Globalization;
using System.Text;

namespace Foundgine.Federation.Sync;

public sealed class PlanException(string message) : Exception(message);

/// <summary>A message that can never be processed (poison): dead-lettered without retries.</summary>
public sealed class InvalidEventException(string message) : Exception(message);

/// <summary>
/// Tenancy rules of the sync plane (codegen/output/&lt;set&gt;/sync/sync-plan.v1.json <c>tenancy</c>): every row, event and projection record belongs to
/// exactly one tenant, and the tenant is the first column of every key. Same rules as the Python runtime.
/// </summary>
public static class Tenancy
{
    /// <summary>Envelope schema version 2: <c>tenant</c> is a required envelope field.</summary>
    public const int EnvelopeVersion = 2;

    /// <summary>The tenant of domains/&lt;d&gt;/data.yaml; data.&lt;tenant&gt;.yaml adds another tenant's rows.</summary>
    public const string DefaultTenant = "dev-tenant";

    public const int MaxLength = 128;

    /// <summary>
    /// A tenant id is a non-empty printable string without surrounding whitespace, at most 128 characters. It is data the owner
    /// service vouches for (like every other field of its events); it is never taken from an unauthenticated source.
    /// </summary>
    public static string Check(object? value)
    {
        if (value is not string s || s.Length == 0 || s != s.Trim())
            throw new ArgumentException($"invalid tenant {Describe(value)}: expected 1-{MaxLength} printable characters, no surrounding space");
        var count = 0;
        foreach (var rune in s.EnumerateRunes())
        {
            count++;
            if (!Printable(rune))
                throw new ArgumentException($"invalid tenant {Describe(value)}: expected 1-{MaxLength} printable characters, no surrounding space");
        }
        if (count > MaxLength)
            throw new ArgumentException($"invalid tenant of {count} characters: expected 1-{MaxLength} printable characters, no surrounding space");
        return s;
    }

    private static string Describe(object? value) => value is null ? "null" : $"'{value}'";

    private static bool Printable(Rune r) => r.Value == ' ' || Rune.GetUnicodeCategory(r) is not (
        UnicodeCategory.Control or UnicodeCategory.Format or UnicodeCategory.Surrogate or UnicodeCategory.PrivateUse
        or UnicodeCategory.OtherNotAssigned or UnicodeCategory.LineSeparator or UnicodeCategory.ParagraphSeparator
        or UnicodeCategory.SpaceSeparator);

    /// <summary>Kafka key of an event: <c>&lt;tenant&gt;:&lt;aggregate id&gt;</c>.</summary>
    public static string MessageKey(string tenant, string aggregate) => $"{Check(tenant)}:{aggregate}";

    /// <summary>
    /// data.yaml is tenant <see cref="DefaultTenant"/>, data.&lt;tenant&gt;.yaml another tenant. An empty tenant name or a tenant
    /// given twice is an error, never silently merged or ignored (the rule of the in-memory domain providers).
    /// </summary>
    public static IReadOnlyDictionary<string, string> DataFiles(string domainDirectory)
    {
        var files = new Dictionary<string, string>(StringComparer.Ordinal);
        var defaultFile = Path.Combine(domainDirectory, "data.yaml");
        if (File.Exists(defaultFile)) files[DefaultTenant] = defaultFile;
        var others = Directory.GetFiles(domainDirectory, "data.*.yaml")
            .Where(p => Path.GetFileName(p) is { Length: >= 10 } n && n.StartsWith("data.", StringComparison.Ordinal)
                        && n.EndsWith(".yaml", StringComparison.Ordinal) && n != "data.yaml")
            .OrderBy(p => p, StringComparer.Ordinal);
        foreach (var path in others)
        {
            var name = Path.GetFileName(path);
            var tenant = name["data.".Length..^".yaml".Length];
            if (tenant.Length == 0 || files.ContainsKey(tenant))
                throw new PlanException($"duplicate or empty tenant data file {name}");
            files[Tenancy.Check(tenant)] = path;
        }
        return files;
    }
}
