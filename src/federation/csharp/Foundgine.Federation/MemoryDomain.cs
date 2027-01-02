using System.Globalization;
using System.Text.RegularExpressions;

namespace Foundgine.Federation;

/// <summary>One grouped result row: the shared identity plus measure values (a string, or a sorted list of strings for "collect").</summary>
public sealed record DomainRow(string Identity, IReadOnlyList<KeyValuePair<string, object?>> Values);
public sealed record DomainResponse(string Domain, string Capability, string Fingerprint, IReadOnlyList<DomainRow> Rows)
{
    /// <summary>The asked identities this domain knows; null when none were asked or the domain keeps no register.</summary>
    public IReadOnlyList<string>? Recognised { get; init; }
}

public class DomainAccessDeniedException(string message) : Exception(message);
public sealed class DeniedException(string message) : DomainAccessDeniedException(message);

/// <summary>
/// In-memory provider for one domain, driven only by that domain's YAML. It enforces the capability's required
/// claims itself, so a domain stays its own security boundary even when the orchestrator already checked.
/// Mirrors the Java <c>MemoryDomain</c> class.
/// </summary>
public sealed partial class MemoryDomain(FederationDomain domain)
{
    [GeneratedRegex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$", RegexOptions.CultureInvariant)]
    private static partial Regex IsoDate();

    public FederationDomain Definition => domain;

    /// <summary>Publishes the exact contract pinned by the federation root; provider data is deliberately excluded.</summary>
    public DomainMetadata Metadata() => new(domain.Name, domain.Version, domain.Fingerprint,
        domain.Models.Select(m => m.Name).Order(StringComparer.Ordinal).ToArray(),
        domain.Capabilities.OrderBy(c => c.Name, StringComparer.Ordinal).ToDictionary(
            c => c.Name, c => (IReadOnlyList<string>)c.RequiredClaims.Order(StringComparer.Ordinal).ToArray(), StringComparer.Ordinal));

    public DomainResponse Execute(string capabilityName, IReadOnlyList<string>? identities, string? asOf, CallerContext? caller,
        string? after = null, int? limit = null, IReadOnlyList<FieldFilter>? filters = null)
    {
        var capability = domain.Capability(capabilityName)
            ?? throw new ArgumentException($"Unknown capability {domain.Name}.{capabilityName}");
        if (caller is null || !capability.RequiredClaims.All(caller.Claims.Contains))
            throw new DeniedException($"Caller lacks the claims required by {domain.Name}.{capabilityName}.");
        // The tenant comes from the verified credential, never from the request; a caller without one reads nothing.
        if (string.IsNullOrEmpty(caller.Tenant))
            throw new DeniedException($"Caller has no tenant for {domain.Name}.{capabilityName}.");
        var data = domain.DataFor(caller.Tenant);
        if (asOf is null || !IsoDate().IsMatch(asOf)) throw new ArgumentException("asOf must be an ISO date");
        var model = domain.Model(capability.Model)!;
        // Filtering on a field reveals it, so a filter needs the same claims as reading the field.
        var conditions = (filters ?? []).Select(x =>
        {
            var measure = capability.Kind == "records" ? capability.Measures.FirstOrDefault(m => m.Name == x.Field) : null;
            if (measure is null) throw new ArgumentException($"{domain.Name}.{capability.Name} cannot filter on '{x.Field}'");
            if (!measure.RequiredClaims.All(caller.Claims.Contains))
                throw new DeniedException($"Caller lacks the claims required to filter on '{x.Field}'.");
            var property = model.Property(measure.Property!)!;
            RecordFilters.Validate(x, property.Type, asOf);
            return (Filter: x, Property: property);
        }).ToArray();
        var filter = identities is null ? null : new HashSet<string>(identities, StringComparer.Ordinal);
        var groups = new SortedDictionary<string, List<IReadOnlyDictionary<string, string?>>>(StringComparer.Ordinal);
        if (data.TryGetValue(model.Name, out var source))
            foreach (var row in source)
            {
                if (!capability.Where.All(p => Matches(p, row.GetValueOrDefault(p.Property), asOf))) continue;
                if (!conditions.All(c => RecordFilters.Matches(c.Filter, c.Property.Type, row.GetValueOrDefault(c.Property.Name), asOf))) continue;
                var identity = Identity(model, data, row, capability.Identity);
                if (identity is null || (filter is not null && !filter.Contains(identity))) continue;
                if (!groups.TryGetValue(identity, out var list)) groups[identity] = list = [];
                list.Add(row);
            }
        var rows = new List<DomainRow>();
        // A selected field narrows the row to it and the ID, so nothing else leaves the domain.
        var selected = conditions.Where(c => c.Filter.Op == "select").Select(c => c.Filter.Field).ToHashSet(StringComparer.Ordinal);
        var fields = capability.Measures.Where(m => m.RequiredClaims.All(caller.Claims.Contains)
            && (selected.Count == 0 || m.Name == "Id" || selected.Contains(m.Name))).ToArray();
        var page = groups.Where(g => after is null || string.CompareOrdinal(g.Key, after) > 0).Take(limit ?? int.MaxValue);
        foreach (var (identity, grouped) in page)
            rows.Add(new DomainRow(identity, fields.Select(m => KeyValuePair.Create(m.Name, Measure(m, grouped))).ToArray()));
        string[]? recognised = null;
        if (identities is not null && domain.IdentityRegister?.Split('.') is [var registerModel, var registerProperty])
        {
            var known = data.TryGetValue(registerModel, out var register)
                ? register.Select(r => r.GetValueOrDefault(registerProperty)).OfType<string>().ToHashSet(StringComparer.Ordinal) : [];
            recognised = identities.Where(known.Contains).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray();
        }
        return new DomainResponse(domain.Name, capability.Name, domain.Fingerprint, rows) { Recognised = recognised };
    }

    private static string? Identity(FederationModel model, IReadOnlyDictionary<string, IReadOnlyList<IReadOnlyDictionary<string, string?>>> data,
        IReadOnlyDictionary<string, string?> row, string path)
    {
        var parts = path.Split('.');
        if (parts.Length == 1) return row.GetValueOrDefault(parts[0]);
        var rel = model.Relationship(parts[0])!;
        var key = row.GetValueOrDefault(rel.SourceProperty);
        if (data.TryGetValue(rel.Target, out var targets))
            foreach (var target in targets)
                if (key is not null && key == target.GetValueOrDefault(rel.TargetProperty)) return target.GetValueOrDefault(parts[1]);
        return null;
    }

    private static bool Matches(FederationPredicate p, string? actual, string asOf)
    {
        if (actual is null) return false;
        var expected = p.Value == "$asOf" ? asOf : p.Value;
        return p.Op switch
        {
            "eq" => actual == expected,
            "ne" => actual != expected,
            "in" => p.Values.Contains(actual),
            "before" => string.CompareOrdinal(actual, expected) < 0,
            "after" => string.CompareOrdinal(actual, expected) > 0,
            _ => throw new InvalidOperationException(p.Op),
        };
    }

    private static object? Measure(FederationMeasure m, List<IReadOnlyDictionary<string, string?>> rows) => m.Kind switch
    {
        "value" => rows[0].GetValueOrDefault(m.Property!),
        "count" => rows.Count.ToString(CultureInfo.InvariantCulture),
        // decimal keeps the scale of its operands, like Java's BigDecimal.add, so "1200.00" + "800.00" is "2000.00".
        "sum" => rows.Select(r => decimal.Parse(r[m.Property!]!, NumberStyles.Number, CultureInfo.InvariantCulture))
            .Aggregate(0m, (a, b) => a + b).ToString(CultureInfo.InvariantCulture),
        "collect" => rows.Select(r => r[m.Property!]!).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray(),
        _ => throw new InvalidOperationException(m.Kind),
    };
}
