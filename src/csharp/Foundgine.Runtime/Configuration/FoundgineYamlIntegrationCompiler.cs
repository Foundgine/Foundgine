using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Text.Json.Nodes;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Compiles selected YAML source declarations into immutable-shaped DB/API descriptors.
/// This stage resolves declarative references only; connection strings, base URLs, credentials,
/// clients and providers remain host-owned and are deliberately not loaded here.
/// </summary>
public static class FoundgineYamlIntegrationCompiler
{
    public static FoundgineYamlIntegrationPlan Compile(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        var activation = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, selectedVersions);
        var root = compilation.Document;
        var modelNodes = (root["models"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
            .ToDictionary(x => (Text(x["name"]), Text(x["version"])), x => x);

        var database = new List<FoundgineYamlDatabaseSource>();
        var apiSources = new List<FoundgineYamlApiSource>();
        var selectedApiDomains = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        foreach (var model in activation.Models)
        {
            if (model.Database is { } db)
                database.Add(new FoundgineYamlDatabaseSource(model.Name, model.Version, db.ConnectionRef,
                    db.Schema, db.Table, Array.AsReadOnly(db.Key.ToArray()),
                    new ReadOnlyDictionary<string, string>(db.PropertyMappings.ToDictionary(x => x.Key, x => x.Value, StringComparer.Ordinal))));
            if (model.Api is { } api)
            {
                var domain = FindHttpDomain(root, api.DomainRef);
                if (domain is null)
                    throw Invalid($"API model '{model.Name}' references missing HTTP domain '{api.DomainRef}'.");
                if (String(domain["baseUrlRef"]) is null)
                    throw Invalid($"HTTP domain '{api.DomainRef}' must declare baseUrlRef; the host resolves its value.");
                selectedApiDomains[api.DomainRef] = domain;
                apiSources.Add(new FoundgineYamlApiSource(model.Name, model.Version, api.DomainRef,
                    Array.AsReadOnly(api.EndpointRefs.ToArray()), api.AuthenticationRef));
            }
        }

        var apiDomains = new List<FoundgineYamlApiDomain>();
        var endpointOwners = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var pair in selectedApiDomains.OrderBy(x => x.Key, StringComparer.Ordinal))
        {
            var domain = pair.Value;
            var domainId = Text(domain["id"]);
            var endpoints = new List<FoundgineYamlHttpEndpoint>();
            foreach (var endpoint in (domain["endpoints"] as JsonArray ?? new JsonArray()).OfType<JsonObject>())
            {
                var endpointId = Text(endpoint["id"]);
                endpointOwners[endpointId] = domainId;
                endpoints.Add(new FoundgineYamlHttpEndpoint(endpointId, Text(endpoint["method"]), Text(endpoint["path"]),
                    new ReadOnlyDictionary<string, string>(StringMap(endpoint["query"])),
                    new ReadOnlyDictionary<string, string>(StringMap(endpoint["headers"])), String(endpoint["requestContract"]),
                    String(endpoint["responseContract"]), String(endpoint["timeout"]), String(endpoint["idempotencyKey"]),
                    Retry(endpoint["retry"])));
            }
            apiDomains.Add(new FoundgineYamlApiDomain(domainId, Text(domain["baseUrlRef"]),
                String(domain["authenticationRef"]), Array.AsReadOnly(endpoints.ToArray())));
        }

        var operations = new List<FoundgineYamlOperationBinding>();
        foreach (var modelBinding in activation.Models)
        {
            var node = modelNodes[(modelBinding.Name, modelBinding.Version)];
            var modelDomain = modelBinding.Api?.DomainRef;
            // The model declares the operation contract; the data-source integration owns how it executes.
            var policies = FoundgineYamlConfigurationCompiler.DataSourceIntegration(root, modelBinding.Name, modelBinding.Version)?["operations"] as JsonObject;
            foreach (var operation in (node["operations"] as JsonArray ?? new JsonArray()).OfType<JsonObject>())
            {
                var policy = policies?[Text(operation["id"])] as JsonObject;
                var endpointRef = String(policy?["endpointRef"]);
                if (endpointRef is not null && (!endpointOwners.TryGetValue(endpointRef, out var owner)
                    || !string.Equals(owner, modelDomain, StringComparison.Ordinal)
                    || modelBinding.Api is null || !modelBinding.Api.EndpointRefs.Contains(endpointRef, StringComparer.Ordinal)))
                    throw Invalid($"Operation '{Text(operation["id"])}' on '{modelBinding.Name}' references endpoint '{endpointRef}' outside its selected API source binding.");
                operations.Add(new FoundgineYamlOperationBinding(modelBinding.Name, modelBinding.Version,
                    Text(operation["id"]), Text(operation["type"]), endpointRef,
                    Array.AsReadOnly(Strings(policy?["hookRefs"])), String(operation["inputContract"]), String(operation["outputContract"]),
                    Array.AsReadOnly(Strings(operation["requiredClaims"])), String(policy?["timeout"]), String(policy?["idempotencyKey"]),
                    Retry(policy?["retry"])));
            }
        }

        var mappings = CompileMappings(root);
        return new FoundgineYamlIntegrationPlan(activation.DomainName, activation.DomainVersion,
            compilation.Fingerprint, Array.AsReadOnly(database.ToArray()), Array.AsReadOnly(apiSources.ToArray()),
            Array.AsReadOnly(apiDomains.ToArray()), Array.AsReadOnly(operations.ToArray()), Array.AsReadOnly(mappings));
    }

    /// <summary>Compiles the normalized integration plan into the existing Core IntegrationMetadata contract.</summary>
    public static Foundgine.Core.Semantic.Metadata.IntegrationMetadata CompileMetadata(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        var plan = Compile(compilation, selectedVersions);
        var database = plan.DatabaseSources.Select(x => new Foundgine.Core.Semantic.Metadata.DatabaseSourceMetadata(
            x.ModelName, x.ModelVersion, x.ConnectionRef, x.Schema, x.Table, x.Key, x.PropertyMappings)).ToArray();
        var apiSources = plan.ApiSources.Select(x => new Foundgine.Core.Semantic.Metadata.ApiSourceMetadata(
            x.ModelName, x.ModelVersion, x.DomainRef, x.EndpointRefs, x.AuthenticationRef)).ToArray();
        var domains = plan.ApiDomains.Select(domain => new Foundgine.Core.Semantic.Metadata.ApiDomainMetadata(
            domain.Id, domain.BaseUrlRef, domain.AuthenticationRef,
            domain.Endpoints.Select(endpoint => new Foundgine.Core.Semantic.Metadata.ApiEndpointMetadata(
                endpoint.Id, endpoint.Method, endpoint.Path, endpoint.Query, endpoint.Headers,
                endpoint.RequestContract, endpoint.ResponseContract, endpoint.Timeout, endpoint.IdempotencyKey,
                ToCoreRetry(endpoint.Retry))).ToArray())).ToArray();
        var operations = plan.Operations.Select(operation => new Foundgine.Core.Semantic.Metadata.IntegrationOperationMetadata(
            operation.ModelName, operation.ModelVersion, operation.Id, operation.Type, operation.EndpointRef,
            operation.HookRefs, operation.InputContract, operation.OutputContract, operation.RequiredClaims,
            operation.Timeout, operation.IdempotencyKey, ToCoreRetry(operation.Retry))).ToArray();
        var metadata = new Foundgine.Core.Semantic.Metadata.IntegrationMetadata(plan.DomainName, plan.DomainVersion,
            plan.ConfigurationFingerprint, Array.AsReadOnly(database), Array.AsReadOnly(apiSources),
            Array.AsReadOnly(domains), Array.AsReadOnly(operations));
        metadata = metadata with
        {
            Mappings = Array.AsReadOnly(plan.Mappings.Select(x =>
                new Foundgine.Core.Semantic.Metadata.IntegrationMappingMetadata(x.Id, x.Kind, x.Source, x.Target, x.TransformRef, x.Required)).ToArray()),
            Models = BuildModelMetadata(compilation, selectedVersions),
            Authentication = BuildAuthenticationMetadata(compilation.Document)
        };
        FoundgineYamlIntegrationValidator.Validate(metadata.Models);
        return metadata;
    }

    /// <summary>Registers the compiled provider-neutral integration contract in the existing metadata registry.</summary>
    public static Foundgine.Core.Semantic.Metadata.IntegrationMetadata RegisterMetadata(
        FoundgineYamlCompilation compilation,
        Foundgine.Core.Semantic.Metadata.MetadataRegistry registry,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(registry);
        var metadata = CompileMetadata(compilation, selectedVersions);
        registry.Register(metadata);
        return metadata;
    }

    private static IReadOnlyList<Foundgine.Core.Semantic.Metadata.IntegrationModelMetadata> BuildModelMetadata(
        FoundgineYamlCompilation compilation, IReadOnlyDictionary<string, string>? selectedVersions)
    {
        var activation = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, selectedVersions);
        var nodes = (compilation.Document["models"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
            .ToDictionary(x => (Text(x["name"]), Text(x["version"])), x => x);
        var result = new List<Foundgine.Core.Semantic.Metadata.IntegrationModelMetadata>();
        foreach (var binding in activation.Models)
        {
            var node = nodes[(binding.Name, binding.Version)];
            var properties = (node["properties"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
                .Select(x => new Foundgine.Core.Semantic.Metadata.IntegrationPropertyMetadata(
                    Text(x["name"]), Text(x["type"]),
                    x["nullable"] is JsonValue nullable && nullable.TryGetValue<bool>(out var flag) && flag)).ToArray();
            var relationships = ((node["semantic"] as JsonObject)?["relationships"] as JsonArray ?? new JsonArray())
                .OfType<JsonObject>().Select(x => new Foundgine.Core.Semantic.Metadata.IntegrationRelationshipMetadata(
                    Text(x["name"]), Text(x["target"]), String(x["cardinality"]) == "many",
                    String(x["sourceProperty"]), String(x["targetProperty"]))).ToArray();
            // The read requirement is declared under models[].security.operations.read, when present.
            var read = ((node["security"] as JsonObject)?["operations"] as JsonObject)?["read"] as JsonObject;
            var policyRefs = String(read?["policyRef"]) is { } policy ? new[] { policy } : Array.Empty<string>();
            result.Add(new Foundgine.Core.Semantic.Metadata.IntegrationModelMetadata(
                binding.Name, binding.Version, Array.AsReadOnly(properties), Array.AsReadOnly(relationships),
                Array.AsReadOnly(Strings(read?["requiredClaims"])),
                read?["tenantRequired"] is JsonValue tenant && tenant.TryGetValue<bool>(out var required) && required,
                Array.AsReadOnly(policyRefs)));
        }
        return Array.AsReadOnly(result.ToArray());
    }

    private static IReadOnlyList<Foundgine.Core.Semantic.Metadata.IntegrationAuthenticationMetadata> BuildAuthenticationMetadata(JsonObject root) =>
        Array.AsReadOnly((root["authentication"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
            .Select(x => new Foundgine.Core.Semantic.Metadata.IntegrationAuthenticationMetadata(
                Text(x["id"]), Text(x["type"]), Text(x["credentialRef"]))).ToArray());

    private static FoundgineYamlMapping[] CompileMappings(JsonObject root)
    {
        var mappings = (root["mappings"] as JsonArray ?? new JsonArray()).OfType<JsonObject>().ToArray();
        var services = (root["services"] as JsonArray ?? new JsonArray()).OfType<JsonObject>()
            .Select(x => String(x["id"])).Where(x => x is not null).Cast<string>().ToHashSet(StringComparer.Ordinal);
        var ids = new HashSet<string>(StringComparer.Ordinal);
        var writes = new HashSet<string>(StringComparer.Ordinal);
        var joins = new HashSet<string>(StringComparer.Ordinal);
        var result = new List<FoundgineYamlMapping>();
        foreach (var mapping in mappings)
        {
            var id = Text(mapping["id"]); var kind = Text(mapping["kind"]);
            var source = Text(mapping["source"]); var target = Text(mapping["target"]);
            var transform = String(mapping["transformRef"]);
            if (!ids.Add(id)) throw Invalid($"Duplicate mapping id '{id}'.");
            if (kind is not ("property" or "request" or "response" or "cross-entity" or "transformation"))
                throw Invalid($"Mapping '{id}' has unsupported kind '{kind}'.");
            // property, response and transformation all write the target value; request mappings write a source parameter;
            // cross-entity declares a join and is unique among joins.
            var writesTarget = kind is "property" or "response" or "transformation";
            if ((writesTarget && !writes.Add(target)) || (kind == "cross-entity" && !joins.Add(target)))
                throw Invalid($"Mapping target '{target}' is declared more than once; mapping is ambiguous.");
            if ((kind == "transformation" || transform is not null) && (transform is null || !services.Contains(transform)))
                throw Invalid($"Mapping '{id}' requires a registered host transformation service '{transform ?? "(missing)"}'.");
            result.Add(new FoundgineYamlMapping(id, kind, source, target, transform,
                mapping["required"] is JsonValue required && required.TryGetValue<bool>(out var value) && value));
        }
        return result.ToArray();
    }

    private static Foundgine.Core.Semantic.Metadata.IntegrationRetryPolicyMetadata? ToCoreRetry(FoundgineYamlRetryPolicy? retry) =>
        retry is null ? null : new Foundgine.Core.Semantic.Metadata.IntegrationRetryPolicyMetadata(
            retry.MaxAttempts, retry.InitialDelay, retry.MaxDelay, retry.RetryOn);

    private static JsonObject? FindHttpDomain(JsonObject root, string id) =>
        (root["extensions"]?["foundgine.http"]?["domains"] as JsonArray ?? new JsonArray())
            .OfType<JsonObject>().FirstOrDefault(x => string.Equals(String(x["id"]), id, StringComparison.Ordinal));

    private static FoundgineYamlRetryPolicy? Retry(JsonNode? node) => node is JsonObject retry
        ? new FoundgineYamlRetryPolicy(Int(retry["maxAttempts"]), String(retry["initialDelay"]),
            String(retry["maxDelay"]), Array.AsReadOnly(Strings(retry["retryOn"]))) : null;

    private static Dictionary<string, string> StringMap(JsonNode? node) => node is JsonObject obj
        ? obj.ToDictionary(x => x.Key, x => Text(x.Value), StringComparer.Ordinal)
        : new Dictionary<string, string>(StringComparer.Ordinal);

    private static string[] Strings(JsonNode? node) => node is JsonArray array
        ? array.Select(String).Where(x => x is not null).Cast<string>().ToArray() : Array.Empty<string>();

    private static int? Int(JsonNode? node) => node is JsonValue value && value.TryGetValue<int>(out var number) ? number : null;
    private static string? String(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text) ? text : null;
    private static string Text(JsonNode? node) => String(node) ?? throw Invalid("A required integration descriptor value is missing.");
    private static FoundgineYamlConfigurationException Invalid(string error) => new(new[] { error });
}
