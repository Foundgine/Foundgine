using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Workflow;
using Temporalio.Activities;
using Temporalio.Exceptions;
using System.Text.Json;

namespace Foundgine.Extensions.Temporal.Activities;

/// <summary>
/// Performs network discovery outside deterministic workflow code. The returned metadata becomes part of Temporal
/// history, so replay uses the exact snapshot returned by this activity rather than fetching newer domain metadata.
/// Only domains pinned by the grounded plan are queried when a required-domain list is supplied.
/// </summary>
public sealed class FoundgineDomainMetadataDiscoveryActivity(
    FoundgineDomainMetadataCatalog catalog,
    IIntentDomainMetadataClient client)
{
    public const string ActivityName = "foundgine.domain-metadata.discover";

    [Activity(ActivityName)]
    public Task<IntentDomainMetadata[]> DiscoverAsync(string[] requiredDomains) =>
        DiscoverAsync((IReadOnlyCollection<string>?)requiredDomains, ActivityExecutionContext.Current.CancellationToken);

    public Task<IntentDomainMetadata[]> DiscoverAsync(string[] requiredDomains, CancellationToken cancellationToken) =>
        DiscoverAsync((IReadOnlyCollection<string>?)requiredDomains, cancellationToken);

    public Task<IntentDomainMetadata[]> DiscoverAsync(CancellationToken cancellationToken = default) =>
        DiscoverAsync((IReadOnlyCollection<string>?)null, cancellationToken);

    public async Task<IntentDomainMetadata[]> DiscoverAsync(
        IReadOnlyCollection<string>? requiredDomains, CancellationToken cancellationToken)
    {
        var registrations = catalog.Registrations;
        if (requiredDomains is { Count: > 0 })
        {
            if (requiredDomains.Distinct(StringComparer.OrdinalIgnoreCase).Count() != requiredDomains.Count)
                throw new ApplicationFailureException("The workflow plan contains duplicate required domain identities.",
                    errorType: "DomainMetadataRequirementDuplicate", nonRetryable: true);
            var byDomain = registrations.ToDictionary(x => x.Domain, StringComparer.OrdinalIgnoreCase);
            var missing = requiredDomains.Where(domain => !byDomain.ContainsKey(domain)).ToArray();
            if (missing.Length > 0)
                throw new ApplicationFailureException($"No metadata endpoint is registered for required domain(s): {string.Join(", ", missing)}.",
                    errorType: "DomainMetadataEndpointMissing", nonRetryable: true);
            registrations = requiredDomains.Select(domain => byDomain[domain]).ToArray();
        }
        if (registrations.Count == 0) return Array.Empty<IntentDomainMetadata>();

        var results = new List<IntentDomainMetadata>(registrations.Count);
        foreach (var registration in registrations)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var metadata = await client.GetAsync(registration.BaseAddress, cancellationToken).ConfigureAwait(false);
            try
            {
                metadata.Validate();
            }
            catch (JsonException ex)
            {
                throw new ApplicationFailureException($"Domain metadata from '{registration.Domain}' is invalid.", ex,
                    errorType: "DomainMetadataInvalid", nonRetryable: true);
            }
            if (!string.Equals(metadata.Domain, registration.Domain, StringComparison.OrdinalIgnoreCase))
                throw new ApplicationFailureException(
                    $"Domain metadata identity mismatch. Configured '{registration.Domain}', endpoint returned '{metadata.Domain}'.",
                    errorType: "DomainMetadataIdentityMismatch", nonRetryable: true);
            results.Add(metadata);
        }

        if (results.Select(x => x.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() != results.Count)
            throw new ApplicationFailureException("Domain metadata discovery returned duplicate domain identities.",
                errorType: "DomainMetadataIdentityDuplicate", nonRetryable: true);

        return results.OrderBy(x => x.Domain, StringComparer.Ordinal).ToArray();
    }
}
