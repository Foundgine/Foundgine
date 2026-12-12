using System.Globalization;
using System.Text.Json;
using Foundgine.Extensions.Temporal.Activities;
using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Federation;

namespace Foundgine.Federation.Temporal;

/// <summary>Obtains a short-lived domain-scoped service credential for one activity attempt.</summary>
public interface IFederationDomainCredentialProvider
{
    ValueTask<string> GetBearerTokenAsync(string domain, string tenantId, string initiator,
        CancellationToken cancellationToken = default);
}

/// <summary>Host-owned endpoint registry. Domain URLs are configuration, never workflow or intent input.</summary>
public sealed class FederationDomainEndpointCatalog
{
    private readonly IReadOnlyDictionary<string, IDomainEndpoint> _endpoints;

    public FederationDomainEndpointCatalog(IEnumerable<IDomainEndpoint> endpoints) =>
        _endpoints = DomainEndpoints.ByDomain(endpoints);

    public IDomainEndpoint GetRequired(string domain) => _endpoints.TryGetValue(domain, out var endpoint)
        ? endpoint
        : throw new InvalidOperationException($"No trusted endpoint is registered for federation domain '{domain}'.");
}

/// <summary>Payload contract for the sample workflow's evaluation date.</summary>
public sealed record FederatedCustomerHealthRequest(string AsOf);

/// <summary>
/// One generic activity adapter executes any grounded domain capability. Domain and capability names come from
/// the validated step; endpoints, credentials and operation registration remain host-owned.
/// </summary>
public sealed class FederatedDomainCapabilityOperation(
    FederationDomainEndpointCatalog endpoints,
    IFederationDomainCredentialProvider credentials) : IFoundgineTemporalOperation
{
    public const string OperationName = "foundgine.federation.domain-capability";
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public string Name => OperationName;

    public async Task<FoundgineOperationResult> ExecuteAsync(
        FoundgineOperationContext context, CancellationToken cancellationToken)
    {
        if (Convert.ToBoolean(context.IsCompensation))
            throw new FoundgineNonRetryableOperationException("Read-only federation capability activities do not support compensation.");
        var grounding = context.Grounding
            ?? throw new FoundgineNonRetryableOperationException("Federated capability execution requires grounded step provenance.");
        var federation = context.Federation
            ?? throw new FoundgineNonRetryableOperationException("Federated capability execution requires its compiled workflow declaration.");
        var anchor = federation.IdentityAnchors?.SingleOrDefault(x =>
            string.Equals(x.Domain, grounding.Domain, StringComparison.OrdinalIgnoreCase))
            ?? throw new FoundgineNonRetryableOperationException($"No identity anchor is configured for '{grounding.Domain}'.");

        FederatedCustomerHealthRequest request;
        try
        {
            request = JsonSerializer.Deserialize<FederatedCustomerHealthRequest>(context.PayloadJson, Json)
                ?? throw new JsonException("The workflow payload is empty.");
        }
        catch (JsonException ex)
        {
            throw new FoundgineNonRetryableOperationException("The workflow payload must contain an ISO date 'asOf' value.", ex);
        }
        if (string.IsNullOrWhiteSpace(request.AsOf) || !DateOnly.TryParseExact(request.AsOf, "yyyy-MM-dd", CultureInfo.InvariantCulture,
                DateTimeStyles.None, out _))
            throw new FoundgineNonRetryableOperationException("The workflow payload 'asOf' value must use yyyy-MM-dd.");

        var declaredCapabilities = grounding.Capabilities
            .Select(value => ParseCapability(grounding.Domain, value))
            .Distinct(StringComparer.Ordinal)
            .ToArray();
        if (declaredCapabilities.Length == 0)
            throw new FoundgineNonRetryableOperationException(
                $"Grounded subworkflow '{grounding.Capability}' does not declare executable domain capabilities.");
        var identities = ResolveDependencyIdentities(context.Outputs, grounding.DependsOn, federation);
        var token = await credentials.GetBearerTokenAsync(grounding.Domain, context.TenantId,
            context.Initiator, cancellationToken).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(token))
            throw new FoundgineNonRetryableOperationException($"No service credential was issued for domain '{grounding.Domain}'.");

        var envelopes = new List<CapabilityOutput>(declaredCapabilities.Length);
        foreach (var capability in declaredCapabilities)
        {
            cancellationToken.ThrowIfCancellationRequested();
            DomainResponse response;
            try
            {
                response = endpoints.GetRequired(grounding.Domain).Execute(capability, identities,
                    request.AsOf, token);
            }
            catch (DomainAccessDeniedException ex)
            {
                throw new FoundgineNonRetryableOperationException(
                    $"Domain '{grounding.Domain}' denied capability '{capability}'.", ex);
            }
            catch (ArgumentException ex)
            {
                throw new FoundgineNonRetryableOperationException(
                    $"Domain '{grounding.Domain}' rejected capability '{capability}'.", ex);
            }

            if (!string.Equals(response.Domain, grounding.Domain, StringComparison.OrdinalIgnoreCase) ||
                !string.Equals(response.Capability, capability, StringComparison.Ordinal) ||
                !string.Equals(response.Fingerprint, grounding.MetadataFingerprint, StringComparison.OrdinalIgnoreCase))
                throw new FoundgineNonRetryableOperationException(
                    "The domain response does not match the grounded domain, capability and metadata fingerprint.");

            var rows = response.Rows.Select(row =>
            {
                var values = new Dictionary<string, object?>(StringComparer.Ordinal) { [anchor.Property] = row.Identity };
                foreach (var pair in row.Values) values[pair.Key] = pair.Value;
                return values;
            }).ToArray();
            envelopes.Add(new CapabilityOutput(response.Domain, response.Capability, response.Fingerprint,
                anchor.Property, rows));
        }
        return new FoundgineOperationResult(JsonSerializer.Serialize(envelopes, Json));
    }

    private static IReadOnlyList<string>? ResolveDependencyIdentities(
        IReadOnlyDictionary<string, string?> outputs,
        IReadOnlyList<string> dependencies,
        Foundgine.Extensions.Temporal.Contracts.FoundgineFederatedWorkflowContext federation)
    {
        if (dependencies.Count == 0) return null;
        HashSet<string>? intersection = null;
        foreach (var dependency in dependencies)
        {
            if (!outputs.TryGetValue(dependency, out var json) || string.IsNullOrWhiteSpace(json))
                throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' has no output.");
            JsonDocument document;
            try { document = JsonDocument.Parse(json); }
            catch (JsonException ex)
            {
                throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' returned invalid JSON.", ex);
            }
            using (document)
            {
            JsonElement[] envelopes = document.RootElement.ValueKind == JsonValueKind.Array
                ? document.RootElement.EnumerateArray().Select(x => x).ToArray()
                : new[] { document.RootElement };
            if (envelopes.Length == 0)
                throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' returned no capability envelopes.");
            foreach (var envelope in envelopes)
            {
                var domain = RequiredString(envelope, "domain", dependency);
                var identityProperty = RequiredString(envelope, "identityProperty", dependency);
                var expectedAnchor = federation.IdentityAnchors?.SingleOrDefault(x =>
                    string.Equals(x.Domain, domain, StringComparison.OrdinalIgnoreCase));
                if (expectedAnchor is null || !string.Equals(expectedAnchor.Property, identityProperty, StringComparison.Ordinal))
                    throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' has an unexpected identity anchor.");
                if (!envelope.TryGetProperty("rows", out var rows) || rows.ValueKind != JsonValueKind.Array)
                    throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' has no rows array.");
                var ids = new HashSet<string>(StringComparer.Ordinal);
                foreach (var row in rows.EnumerateArray())
                {
                    if (!row.TryGetProperty(identityProperty, out var id) || id.ValueKind != JsonValueKind.String ||
                        string.IsNullOrWhiteSpace(id.GetString()))
                        throw new FoundgineNonRetryableOperationException($"Federated dependency '{dependency}' contains an invalid identity.");
                    ids.Add(id.GetString()!);
                }
                if (intersection is null) intersection = ids;
                else intersection.IntersectWith(ids);
            }
            }
        }
        return intersection!.Order(StringComparer.Ordinal).ToArray();
    }

    private static string ParseCapability(string domain, string declared)
    {
        var prefix = domain + ".";
        if (!declared.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) || declared.Length == prefix.Length)
            throw new FoundgineNonRetryableOperationException(
                $"Grounded capability '{declared}' is not owned by domain '{domain}'.");
        return declared[prefix.Length..];
    }

    private static string RequiredString(JsonElement root, string name, string step)
    {
        if (!root.TryGetProperty(name, out var value) || value.ValueKind != JsonValueKind.String ||
            string.IsNullOrWhiteSpace(value.GetString()))
            throw new FoundgineNonRetryableOperationException($"Federated dependency '{step}' is missing '{name}'.");
        return value.GetString()!;
    }

    private sealed record CapabilityOutput(string Domain, string Capability, string MetadataFingerprint,
        string IdentityProperty, IReadOnlyList<Dictionary<string, object?>> Rows);
}

/// <summary>Maps all grounded domain capabilities to the single generic adapter operation.</summary>
public sealed class FederatedDomainCapabilityBindingResolver : IFoundgineTemporalPlanBindingResolver
{
    private readonly HashSet<string> _allowed;

    public FederatedDomainCapabilityBindingResolver(IEnumerable<(string Domain, string Capability, string Version)> capabilities)
    {
        _allowed = capabilities.Select(x => Key(x.Domain, x.Capability, x.Version)).ToHashSet(StringComparer.OrdinalIgnoreCase);
        if (_allowed.Count == 0) throw new ArgumentException("At least one capability binding is required.", nameof(capabilities));
    }

    public FoundgineTemporalOperationBinding Resolve(Foundgine.Workflow.WorkflowIntentComposer.Step step)
    {
        ArgumentNullException.ThrowIfNull(step);
        var capabilities = step.Capabilities.Select(value =>
        {
            var prefix = step.Domain + ".";
            if (!value.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) || value.Length == prefix.Length)
                throw new ArgumentException($"Grounded capability '{value}' is not owned by domain '{step.Domain}'.");
            return Key(step.Domain, value[prefix.Length..], step.Version);
        }).ToArray();
        if (capabilities.Length == 0 || capabilities.Any(capability => !_allowed.Contains(capability)))
            throw new ArgumentException($"No configured federation capability binding exists for grounded subworkflow '{step.Domain}/{step.Capability}@{step.Version}'.");
        return new FoundgineTemporalOperationBinding(FederatedDomainCapabilityOperation.OperationName);
    }

    private static string Key(string domain, string capability, string version) => $"{domain}/{capability}@{version}";
}
