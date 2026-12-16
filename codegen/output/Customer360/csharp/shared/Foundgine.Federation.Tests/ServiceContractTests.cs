using System.Text.Json.Nodes;
using Foundgine.Federation.Sync;
using Xunit;

namespace Foundgine.Federation.Tests;

/// <summary>Generated. Contract of the Customer360 C# services against the YAML definitions, the generated catalog and the sync plan.</summary>
public sealed class ServiceContractTests
{
    private sealed record Case(string Id, string Kind, string? Domain, string? DomainHost, int Port, string Asset, string? Topic, string[] Subscriptions);

    private static readonly Case[] Cases =
    [
        new("crm-api", "owner", "crm", "csharp", 4811, "crm-postgres", "foundgine.api.crm-api.events", []),
        new("finance-api", "owner", "finance", "csharp", 4812, "finance-postgres", "foundgine.api.finance-api.events", []),
        new("commerce-api", "owner", "commerce", "csharp", 4814, "commerce-postgres", "foundgine.api.commerce-api.events", []),
        new("support-api", "owner", "support", "csharp", 4813, "support-postgres", "foundgine.api.support-api.events", []),
        new("customer-health-api", "stitching", null, null, 0, "customer-health-postgres", "foundgine.api.customer-health-api.events", ["crm-api|Customer@v1", "finance-api|BillingAccount@v1", "support-api|Requester@v1", "support-api|Ticket@v1"]),
    ];

    private static readonly FederationDefinition Definition = FederationDefinitions.Load(GeneratedPaths.Definitions());
    private static readonly SyncPlan Plan = SyncPlan.Load(GeneratedPaths.SyncPlan());

    [Fact]
    public void CatalogMatchesTheDefinitions()
    {
        Assert.Equal(GeneratedFederationCatalog.FederationName, Definition.Name);
        Assert.Equal(GeneratedFederationCatalog.FederationVersion, Definition.Version);
        Assert.Equal(GeneratedFederationCatalog.Domains.Length, Definition.Domains.Count);
        foreach (var expected in GeneratedFederationCatalog.Domains)
        {
            var domain = Definition.Domain(expected.Name);
            Assert.NotNull(domain);
            Assert.Equal(expected.Host, domain.Host, ignoreCase: true);
            Assert.Equal(expected.Endpoint, domain.Endpoint);
        }
        foreach (var expected in GeneratedFederationCatalog.Models)
        {
            var model = Definition.Domain(expected.Domain)?.Model(expected.Name, expected.Version);
            Assert.NotNull(model);
            Assert.Equal(expected.Properties.OrderBy(p => p, StringComparer.Ordinal), model.Properties.Select(p => p.Name).OrderBy(p => p, StringComparer.Ordinal));
        }
    }

    [Fact]
    public void ServicesFollowTheirDomains()
    {
        foreach (var c in Cases.Where(c => c.Domain is not null))
        {
            var domain = Definition.Domain(c.Domain!);
            Assert.True(domain is not null, $"{c.Id}: domain {c.Domain}");
            if (c.DomainHost is not null) Assert.Equal(c.DomainHost, domain.Host, ignoreCase: true);
        }
    }

    [Fact]
    public void OwnerPortsAreUniqueAndApartFromTheDomainEndpoints()
    {
        var seen = new HashSet<int>(Definition.Domains.Select(d => new Uri(d.Endpoint).Port));
        foreach (var c in Cases.Where(c => c.Port > 0))
            Assert.True(seen.Add(c.Port), $"{c.Id}: port {c.Port} is already used by a domain endpoint or another service");
    }

    [Fact]
    public void SyncPlanDescribesTheServices()
    {
        foreach (var c in Cases)
        {
            Assert.Contains(c.Id, Plan.ServiceIds);
            JsonObject service = Plan.Service(c.Id);
            Assert.Equal(c.Domain, service.StrOrNull("domain"));
            Assert.Equal(c.Asset, service["database"]!.Str("asset"));
            Assert.Equal(c.Topic, service["events"]!.Str("topic"));
            var subscriptions = service["subscriptions"].Objects().Select(s => s.Str("from") + "|" + s.Str("model")).OrderBy(s => s, StringComparer.Ordinal);
            Assert.Equal(c.Subscriptions.OrderBy(s => s, StringComparer.Ordinal), subscriptions);
        }
    }
}
