using Xunit;
using Temporalio.Exceptions;
using Foundgine.Extensions.Temporal.Activities;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Workflow;

namespace Foundgine.E2E.Tests;

public sealed class TemporalDomainMetadataDiscoveryTests
{
    private static IntentDomainMetadata Metadata(string domain) => new(
        IntentDomainMetadataEndpoint.Schema, domain, "1.0.0", new string('a', 64),
        Array.Empty<IntentModelMetadata>(), Array.Empty<IntentMutationMetadata>(),
        Array.Empty<IntentServiceMetadata>(), Array.Empty<IntentEvidenceMetadata>(),
        Array.Empty<IntentSubworkflowMetadata>());

    [Fact]
    public async Task DiscoversDomainsInStableOrderAndReturnsSnapshots()
    {
        var catalog = new FoundgineDomainMetadataCatalog()
            .Add("ERP", new Uri("https://erp.example/"))
            .Add("CRM", new Uri("https://crm.example/"));
        var client = new StubClient(uri => Metadata(uri.Host.StartsWith("crm", StringComparison.Ordinal) ? "CRM" : "ERP"));
        var activity = new FoundgineDomainMetadataDiscoveryActivity(catalog, client);

        var result = await activity.DiscoverAsync(CancellationToken.None);

        Assert.Equal(new[] { "CRM", "ERP" }, result.Select(x => x.Domain));
        Assert.All(result, x => Assert.Equal(64, x.Fingerprint.Length));
    }

    [Fact]
    public async Task DiscoversOnlyDomainsPinnedByTheGroundedPlan()
    {
        var catalog = new FoundgineDomainMetadataCatalog()
            .Add("ERP", new Uri("https://erp.example/"))
            .Add("CRM", new Uri("https://crm.example/"));
        var requested = new List<string>();
        var activity = new FoundgineDomainMetadataDiscoveryActivity(catalog, new StubClient(uri =>
        {
            requested.Add(uri.Host);
            return Metadata(uri.Host.StartsWith("crm", StringComparison.Ordinal) ? "CRM" : "ERP");
        }));

        var result = await activity.DiscoverAsync(new[] { "CRM" }, CancellationToken.None);

        Assert.Equal(new[] { "CRM" }, result.Select(x => x.Domain));
        Assert.Equal(new[] { "crm.example" }, requested);
    }

    [Fact]
    public async Task RejectsEndpointWhosePublishedDomainDoesNotMatchRegistration()
    {
        var catalog = new FoundgineDomainMetadataCatalog().Add("ERP", new Uri("https://erp.example/"));
        var activity = new FoundgineDomainMetadataDiscoveryActivity(catalog, new StubClient(_ => Metadata("CRM")));

        await Assert.ThrowsAsync<ApplicationFailureException>(() => activity.DiscoverAsync(CancellationToken.None));
    }

    [Fact]
    public void RejectsUnsafeOrDuplicateDomainRegistrations()
    {
        var catalog = new FoundgineDomainMetadataCatalog().Add("ERP", new Uri("https://erp.example/"));
        Assert.Throws<ArgumentException>(() => catalog.Add("ERP", new Uri("https://other.example/")));
        Assert.Throws<ArgumentException>(() => catalog.Add("Bad", new Uri("file:///etc/passwd")));
        Assert.Throws<ArgumentException>(() => catalog.Add("Credentials", new Uri("https://user:secret@example.com/")));
    }

    private sealed class StubClient(Func<Uri, IntentDomainMetadata> factory) : IIntentDomainMetadataClient
    {
        public Task<IntentDomainMetadata> GetAsync(Uri domainApiBaseAddress, CancellationToken cancellationToken = default) =>
            Task.FromResult(factory(domainApiBaseAddress));
    }
}
