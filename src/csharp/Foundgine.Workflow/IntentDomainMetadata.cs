using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Foundgine.Workflow;

public static class IntentDomainMetadataEndpoint
{
    public const string Route = "/.well-known/foundgine/domain-metadata";
    public const string Schema = "foundgine.intent-domain-metadata.v1";
}

/// <summary>Published lexical evidence. Weight is normalized to [0,1]; it is not an authorization score.</summary>
public sealed record IntentAlias(string Value, double Weight, int WeightPercent);
public sealed record IntentFieldMetadata(string Name, string Type, bool Semantic, IReadOnlyList<IntentAlias> Aliases);
public sealed record IntentRelationshipMetadata(string Name, string Target, string Cardinality,
    IReadOnlyList<IntentAlias> Aliases);
public sealed record IntentModelMetadata(string Name, string Version, string Description,
    IReadOnlyList<IntentAlias> Aliases, IReadOnlyList<IntentFieldMetadata> Fields,
    IReadOnlyList<IntentRelationshipMetadata> Relationships, IReadOnlyList<string> Integrations);
public sealed record IntentEvidenceReference(string Name, string Version);
public sealed record IntentEvidenceField(string Name, string Type,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? Required,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? Nullable,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IReadOnlyDictionary<string, object?>? Validation = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Description = null);
public sealed record IntentEvidenceMetadata(string Name, string Version,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Description,
    IReadOnlyList<IntentEvidenceField> Fields);
public sealed record IntentServiceImplementation(string Type,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Workflow);
public sealed record IntentServiceMetadata(string Name, string Version, string Description,
    IReadOnlyList<IntentAlias> Aliases, IReadOnlyList<string> IntentExamples,
    IReadOnlyList<string> Capabilities,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IntentEvidenceReference? Input,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IntentEvidenceReference? Output,
    IntentServiceImplementation Implementation, IReadOnlyList<string> RequiredClaims);
public sealed record IntentSubworkflowModelReference(string Domain, string Name, string Version, string Step);
public sealed record IntentSubworkflowMetadata(string Name, string Version, string Description,
    IReadOnlyList<IntentAlias> Aliases, IReadOnlyList<string> IntentExamples,
    IReadOnlyList<IntentSubworkflowModelReference> Models, IReadOnlyList<string> Capabilities,
    IReadOnlyList<string> Services, IReadOnlyList<string> RequiredClaims);
public sealed record IntentMutationMetadata(string Integration, string Model, string ModelVersion,
    IReadOnlyList<string> Capabilities);

/// <summary>
/// Reflection-free (trim/AOT-safe) JSON metadata for <see cref="IntentDomainMetadata"/>. Same options as before:
/// web defaults and unmapped members rejected. Evidence validation values are <c>object</c>, so the runtime types
/// that can appear in them are registered here; any other runtime type fails at serialization instead of being silently dropped.
/// </summary>
[JsonSourceGenerationOptions(JsonSerializerDefaults.Web, UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow)]
[JsonSerializable(typeof(IntentDomainMetadata))]
[JsonSerializable(typeof(string))]
[JsonSerializable(typeof(bool))]
[JsonSerializable(typeof(int))]
[JsonSerializable(typeof(long))]
[JsonSerializable(typeof(double))]
[JsonSerializable(typeof(decimal))]
[JsonSerializable(typeof(JsonElement))]
[JsonSerializable(typeof(Dictionary<string, object?>))]
[JsonSerializable(typeof(List<object?>))]
[JsonSerializable(typeof(object[]))]
internal sealed partial class IntentDomainMetadataJsonContext : JsonSerializerContext;

/// <summary>Complete, immutable semantic catalogue published by one domain API.</summary>
public sealed record IntentDomainMetadata(string Schema, string Domain, string MetadataVersion, string Fingerprint,
    IReadOnlyList<IntentModelMetadata> Models, IReadOnlyList<IntentMutationMetadata> Mutations,
    IReadOnlyList<IntentServiceMetadata> Services, IReadOnlyList<IntentEvidenceMetadata> Evidence,
    IReadOnlyList<IntentSubworkflowMetadata> Subworkflows)
{
    public string ToJson()
    {
        Validate();
        return JsonSerializer.Serialize(this, IntentDomainMetadataJsonContext.Default.IntentDomainMetadata);
    }

    public static IntentDomainMetadata FromJson(string json)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(json);
        var metadata = JsonSerializer.Deserialize(json, IntentDomainMetadataJsonContext.Default.IntentDomainMetadata)
            ?? throw new JsonException("Domain metadata document is empty.");
        metadata.Validate();
        return metadata;
    }

    public void Validate()
    {
        if (!string.Equals(Schema, IntentDomainMetadataEndpoint.Schema, StringComparison.Ordinal))
            throw new JsonException($"Unsupported domain metadata schema '{Schema}'.");
        if (string.IsNullOrWhiteSpace(Domain) || string.IsNullOrWhiteSpace(MetadataVersion) ||
            string.IsNullOrWhiteSpace(Fingerprint) || Fingerprint.Length != 64 || !Fingerprint.All(Uri.IsHexDigit))
            throw new JsonException("Domain metadata requires a domain, metadata version and SHA-256 fingerprint.");
        var aliases = Models.SelectMany(m => m.Aliases.Concat(m.Fields.SelectMany(f => f.Aliases))
                .Concat(m.Relationships.SelectMany(r => r.Aliases)))
            .Concat(Services.SelectMany(s => s.Aliases))
            .Concat(Subworkflows.SelectMany(s => s.Aliases));
        if (aliases.Any(a => a is null || string.IsNullOrWhiteSpace(a.Value) ||
                !double.IsFinite(a.Weight) || a.Weight is < 0 or > 1))
            throw new JsonException("Domain metadata aliases require a non-empty value and a finite weight in [0,1].");
    }
}

/// <summary>Called from a Temporal Activity/host discovery boundary, never from replay-sensitive workflow code.</summary>
public interface IIntentDomainMetadataClient
{
    Task<IntentDomainMetadata> GetAsync(Uri domainApiBaseAddress, CancellationToken cancellationToken = default);
}

public sealed class HttpIntentDomainMetadataClient(HttpClient httpClient) : IIntentDomainMetadataClient
{
    public async Task<IntentDomainMetadata> GetAsync(Uri domainApiBaseAddress, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(domainApiBaseAddress);
        if (!domainApiBaseAddress.IsAbsoluteUri) throw new ArgumentException("Domain API address must be absolute.", nameof(domainApiBaseAddress));
        var endpoint = new Uri(domainApiBaseAddress, IntentDomainMetadataEndpoint.Route);
        var json = await httpClient.GetStringAsync(endpoint, cancellationToken).ConfigureAwait(false);
        return IntentDomainMetadata.FromJson(json);
    }
}

public sealed record IntentContractReference(string Name, string Version);
public sealed record IntentActivityMetadataReference(string Fingerprint, string MetadataVersion,
    string Endpoint = IntentDomainMetadataEndpoint.Route);
public sealed record IntentActivityContracts(IReadOnlyList<IntentContractReference> Models,
    IReadOnlyList<IntentContractReference> Services, IReadOnlyList<IntentContractReference> Subworkflows);
public sealed record ActivityMetadataEnvelope(string Schema, string Integration, string Domain,
    IntentActivityMetadataReference DomainMetadata, IntentActivityContracts Contracts, object Result,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IntentContractReference? Evidence = null);

public static class ActivityMetadataEnvelopeFactory
{
    public static ActivityMetadataEnvelope Create(string integration, IntentDomainMetadata metadata,
        IReadOnlyList<IntentContractReference> models, IReadOnlyList<IntentContractReference> services,
        IReadOnlyList<IntentContractReference> subworkflows, object result, IntentContractReference? evidence = null)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(integration);
        ArgumentNullException.ThrowIfNull(metadata);
        ArgumentNullException.ThrowIfNull(result);
        if (metadata.Fingerprint.Length != 64 || !metadata.Fingerprint.All(Uri.IsHexDigit))
            throw new ArgumentException("Domain metadata must carry a SHA-256 fingerprint.", nameof(metadata));
        EnsureReferences(models, metadata.Models.Select(x => (x.Name, x.Version)), "model");
        EnsureReferences(services, metadata.Services.Select(x => (x.Name, x.Version)), "service");
        EnsureReferences(subworkflows, metadata.Subworkflows.Select(x => (x.Name, x.Version)), "subworkflow");
        if (evidence is not null) EnsureReferences([evidence], metadata.Evidence.Select(x => (x.Name, x.Version)), "Evidence");
        return new ActivityMetadataEnvelope("foundgine.activity-metadata-envelope.v1", integration, metadata.Domain,
            new IntentActivityMetadataReference(metadata.Fingerprint, metadata.MetadataVersion),
            new IntentActivityContracts(models, services, subworkflows), result, evidence);
    }

    public static void Validate(ActivityMetadataEnvelope envelope, IntentDomainMetadata metadata, string expectedIntegration)
    {
        ArgumentNullException.ThrowIfNull(envelope);
        ArgumentNullException.ThrowIfNull(metadata);
        if (!string.Equals(envelope.Schema, "foundgine.activity-metadata-envelope.v1", StringComparison.Ordinal) ||
            !string.Equals(envelope.Integration, expectedIntegration, StringComparison.Ordinal) ||
            !string.Equals(envelope.Domain, metadata.Domain, StringComparison.OrdinalIgnoreCase) ||
            envelope.DomainMetadata is null || envelope.Contracts is null || envelope.Result is null ||
            !string.Equals(envelope.DomainMetadata.Fingerprint, metadata.Fingerprint, StringComparison.OrdinalIgnoreCase) ||
            !string.Equals(envelope.DomainMetadata.MetadataVersion, metadata.MetadataVersion, StringComparison.Ordinal))
            throw new ArgumentException("Activity metadata envelope does not match the pinned domain metadata snapshot.", nameof(envelope));
        EnsureReferences(envelope.Contracts.Models, metadata.Models.Select(x => (x.Name, x.Version)), "model");
        EnsureReferences(envelope.Contracts.Services, metadata.Services.Select(x => (x.Name, x.Version)), "service");
        EnsureReferences(envelope.Contracts.Subworkflows, metadata.Subworkflows.Select(x => (x.Name, x.Version)), "subworkflow");
        if (envelope.Evidence is not null)
            EnsureReferences([envelope.Evidence], metadata.Evidence.Select(x => (x.Name, x.Version)), "Evidence");
    }

    private static void EnsureReferences(IReadOnlyList<IntentContractReference> references,
        IEnumerable<(string Name, string Version)> published, string kind)
    {
        var known = published.ToHashSet();
        foreach (var reference in references)
            if (!known.Contains((reference.Name, reference.Version)))
                throw new ArgumentException($"Unknown {kind} contract '{reference.Name}@{reference.Version}' in activity metadata.");
    }
}

public sealed record WorkflowIntentCandidate(string Domain, string Kind, string Name, string? Version,
    double Score, IReadOnlyDictionary<string, double> Evidence, IReadOnlyList<string> Capabilities);
public sealed record WorkflowIntentGrounding(string Requirement, string Status, double Confidence, double Margin,
    IReadOnlyList<WorkflowIntentCandidate> Candidates);
public sealed record WorkflowIntentGroundingResult(IReadOnlyList<WorkflowIntentGrounding> Requirements)
{
    public bool Complete => Requirements.Count > 0 && Requirements.All(r => r.Status == "candidate");
}

/// <summary>
/// Deterministic workflow-level lexical ranking over metadata snapshots. It ranks proposals only:
/// the caller must still validate capability, contract, authorization and dependency constraints.
/// </summary>
public static class WorkflowLexicalGrounder
{
    private static readonly Regex TokenPattern = new("[a-z0-9]+", RegexOptions.Compiled | RegexOptions.CultureInvariant);

    public static WorkflowIntentGroundingResult Ground(IReadOnlyList<string> requirements,
        IReadOnlyList<IntentDomainMetadata> domains, double minimumScore = 0.20,
        double minimumMargin = 0.05, int topK = 5)
    {
        ArgumentNullException.ThrowIfNull(requirements);
        ArgumentNullException.ThrowIfNull(domains);
        if (minimumScore is < 0 or > 1 || minimumMargin is < 0 or > 1 || topK < 1)
            throw new ArgumentOutOfRangeException(nameof(minimumScore), "Grounding thresholds must be in [0,1] and topK positive.");

        var output = new List<WorkflowIntentGrounding>();
        foreach (var requirement in requirements)
        {
            var ranked = new List<WorkflowIntentCandidate>();
            foreach (var domain in domains)
            {
                ranked.AddRange(domain.Services.Select(x => Score(requirement, domain.Domain, "service", x.Name,
                    x.Version, x.Description, x.Aliases, x.IntentExamples, x.Capabilities, [], [])));
                ranked.AddRange(domain.Subworkflows.Select(x => Score(requirement, domain.Domain, "subworkflow", x.Name,
                    x.Version, x.Description, x.Aliases, x.IntentExamples, x.Capabilities, [], [])));
                ranked.AddRange(domain.Models.Select(x => Score(requirement, domain.Domain, "model", x.Name,
                    x.Version, x.Description, x.Aliases, [], [], x.Fields.SelectMany(f => f.Aliases).ToArray(),
                    x.Relationships.SelectMany(r => r.Aliases).ToArray())));
            }
            var ordered = ranked.Where(x => x.Score > 0)
                .OrderByDescending(x => x.Score).ThenBy(x => x.Domain, StringComparer.Ordinal)
                .ThenBy(x => x.Kind, StringComparer.Ordinal).ThenBy(x => x.Name, StringComparer.Ordinal)
                .ThenBy(x => x.Version, StringComparer.Ordinal).Take(topK).ToArray();
            var confidence = ordered.FirstOrDefault()?.Score ?? 0;
            var margin = ordered.Length > 1 ? confidence - ordered[1].Score : confidence;
            var status = confidence < minimumScore ? "unmatched" : margin < minimumMargin ? "ambiguous" : "candidate";
            output.Add(new WorkflowIntentGrounding(requirement, status, confidence, margin, ordered));
        }
        return new WorkflowIntentGroundingResult(output);
    }

    private static WorkflowIntentCandidate Score(string query, string domain, string kind, string name,
        string version, string description, IReadOnlyList<IntentAlias> aliases, IReadOnlyList<string> examples,
        IReadOnlyList<string> capabilities, IReadOnlyList<IntentAlias> fieldAliases,
        IReadOnlyList<IntentAlias> relationshipAliases)
    {
        var alias = aliases.Select(a => a.Weight * Similarity(query, a.Value)).DefaultIfEmpty(0).Max();
        var fieldAlias = fieldAliases.Select(a => a.Weight * Similarity(query, a.Value)).DefaultIfEmpty(0).Max();
        var relationshipAlias = relationshipAliases.Select(a => a.Weight * Similarity(query, a.Value)).DefaultIfEmpty(0).Max();
        var example = examples.Select(x => Similarity(query, x)).DefaultIfEmpty(0).Max();
        var desc = Similarity(query, description);
        var nameScore = Similarity(query, name);
        var score = Math.Round(0.40 * alias + 0.15 * example + 0.10 * desc + 0.10 * nameScore +
            0.15 * fieldAlias + 0.10 * relationshipAlias, 6);
        return new WorkflowIntentCandidate(domain, kind, name, version, score,
            new Dictionary<string, double> { ["alias"] = Math.Round(alias, 6), ["intentExample"] = Math.Round(example, 6),
                ["description"] = Math.Round(desc, 6), ["name"] = Math.Round(nameScore, 6),
                ["fieldAlias"] = Math.Round(fieldAlias, 6), ["relationshipAlias"] = Math.Round(relationshipAlias, 6) }, capabilities);
    }

    private static double Similarity(string left, string right)
    {
        if (string.IsNullOrWhiteSpace(left) || string.IsNullOrWhiteSpace(right)) return 0;
        if (string.Equals(left.Trim(), right.Trim(), StringComparison.OrdinalIgnoreCase)) return 1;
        var a = TokenPattern.Matches(left.ToLowerInvariant()).Select(m => m.Value).Where(x => x.Length > 1).ToHashSet();
        var b = TokenPattern.Matches(right.ToLowerInvariant()).Select(m => m.Value).Where(x => x.Length > 1).ToHashSet();
        if (a.Count == 0 || b.Count == 0) return 0;
        return (double)a.Intersect(b).Count() / a.Union(b).Count();
    }
}
