using System.Text.Json;
using Foundgine.Federation;
using Microsoft.Extensions.AI;
using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// The one tool adapter shared by both MAF arms: one narrow tool per domain capability. Identity, tenant and token come only from the
/// host <see cref="ArmExecutionContext"/>; the model supplies no such argument. Every call runs <see cref="AuthorizationParityGate"/> first.
/// </summary>
public sealed class DomainToolkit : IDisposable
{
    private readonly IReadOnlyDictionary<string, HttpDomainEndpoint> endpoints;
    private readonly IReadOnlyList<(string Domain, string Capability, string Description)> capabilities;

    public IReadOnlyList<string> Domains { get; }

    private readonly FederationDefinition federation;

    /// <summary>The business briefing every model-backed arm receives, built from the loaded definitions.</summary>
    public string Briefing(string asOf) => BusinessBriefing.Build(federation, asOf);

    public DomainToolkit(string definitionsRoot)
    {
        federation = FederationDefinitions.Load(definitionsRoot);
        endpoints = federation.Domains.ToDictionary(d => d.Name, d => new HttpDomainEndpoint(d.Name, new Uri(d.Endpoint, UriKind.Absolute)), StringComparer.OrdinalIgnoreCase);
        capabilities = federation.Domains.SelectMany(d => Load(definitionsRoot, d.Name)).ToArray();
        // Only domains that publish capabilities get a specialist; the derived customer-health workflow domain has none here.
        Domains = capabilities.Select(c => c.Domain).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
    }

    private sealed class DomainFile { public List<CapabilityDoc> Capabilities { get; set; } = []; }
    private sealed class CapabilityDoc { public string Name { get; set; } = ""; public string Kind { get; set; } = ""; public string Description { get; set; } = ""; }

    private static IEnumerable<(string, string, string)> Load(string root, string domain)
    {
        var path = Path.Combine(root, "domains", domain, "domain.yaml");
        if (!File.Exists(path)) return [];
        var file = new DeserializerBuilder().WithNamingConvention(CamelCaseNamingConvention.Instance).IgnoreUnmatchedProperties().Build()
            .Deserialize<DomainFile>(File.ReadAllText(path));
        // Record listings are left out, so the benchmark arms keep the same tool set.
        return file.Capabilities.Where(c => c.Kind != "records").Select(c => (domain, c.Name, c.Description));
    }

    /// <summary>Tools for the given domains (null = all), bound to this run's caller context. <paramref name="onCall"/> counts executed tool calls.</summary>
    public IList<AITool> CreateTools(ArmExecutionContext context, Action onCall, IEnumerable<string>? domains = null)
    {
        var allowed = domains?.ToHashSet(StringComparer.OrdinalIgnoreCase);
        return capabilities.Where(c => allowed is null || allowed.Contains(c.Domain)).Select(c => (AITool)AIFunctionFactory.Create(
            () =>
            {
                onCall();
                AuthorizationParityGate.Demand(context, c.Domain, "read");
                var rows = endpoints[c.Domain].Execute(c.Capability, null, context.AsOf, context.CallerBearerToken).Rows;
                return JsonSerializer.Serialize(rows.Select(r => new { identity = r.Identity, values = r.Values.ToDictionary(x => x.Key, x => x.Value) }));
            },
            $"{c.Domain}_{c.Capability}", c.Description)).ToList();
    }

    public void Dispose() { foreach (var e in endpoints.Values) e.Dispose(); }
}
