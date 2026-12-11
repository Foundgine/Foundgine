using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Workflow;
using Temporalio.Activities;
using Temporalio.Exceptions;
using System.Text.Json;

namespace Foundgine.Extensions.Temporal.Activities;

/// <summary>
/// Performs network discovery outside deterministic workflow code. The returned metadata becomes part of Temporal
/// history, so replay uses the exact snapshot returned by this activity rather than fetching newer domain metadata.
/// </summary>
public sealed class FoundgineDomainMetadataDiscoveryActivity(
    FoundgineDomainMetadataCatalog catalog,
    IIntentDomainMetadataClient client)
{
    public const string ActivityName = "foundgine.domain-metadata.discover";

    [Activity(ActivityName)]
    public Task<IntentDomainMetadata[]> DiscoverAsync() =>
        DiscoverAsync(ActivityExecutionContext.Current.CancellationToken);

    public async Task<IntentDomainMetadata[]> DiscoverAsync(CancellationToken cancellationToken)
    {
        var registrations = catalog.Registrations;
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
