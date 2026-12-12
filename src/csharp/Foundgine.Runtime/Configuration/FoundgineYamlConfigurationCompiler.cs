using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Encodings.Web;
using System.Text.RegularExpressions;
using YamlDotNet.RepresentationModel;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Parsed, semantically validated YAML configuration. CanonicalJson and Fingerprint are
/// deterministic across the C# and Java implementations for the shared v1 contract.
/// </summary>
public sealed record FoundgineYamlCompilation(
    JsonObject Document,
    string CanonicalJson,
    string Fingerprint);

/// <summary>
/// YAML v1 front-end compiler. It deliberately produces a normalized, provider-neutral
/// configuration document; activation into runtime providers is a separate host-owned step.
/// </summary>
public static class FoundgineYamlConfigurationCompiler
{
    private static readonly HashSet<string> SecretPropertyNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "password", "clientSecret", "accessToken", "refreshToken", "privateKey", "secret", "token"
    };

    public static FoundgineYamlCompilation Compile(string yaml)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(yaml);
        return CompileDocument(ParseYaml(yaml));
    }

    /// <summary>
    /// Compiles a root file and the files named by its <c>include</c> list. <paramref name="read"/> receives a
    /// '/'-separated path relative to the root file's folder and returns the file's text, or null when it does not exist.
    /// </summary>
    public static FoundgineYamlCompilation Compile(string rootPath, Func<string, string?> read) =>
        CompileDocument(FoundgineYamlIncludeResolver.Resolve(rootPath, read));

    /// <summary>Compiles a YAML file from disk. Included files must stay inside the root file's folder.</summary>
    public static FoundgineYamlCompilation CompileFile(string rootFile)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(rootFile);
        var root = Path.GetFullPath(rootFile);
        var folder = Path.GetDirectoryName(root)!;
        return Compile(Path.GetFileName(root), relative =>
        {
            var current = folder;
            foreach (var segment in relative.Split('/'))
            {
                current = Path.Combine(current, segment);
                // Symbolic links and junctions could point outside the folder, so they are refused.
                if ((File.Exists(current) || Directory.Exists(current))
                    && File.GetAttributes(current).HasFlag(FileAttributes.ReparsePoint) && current != root)
                    throw new FoundgineYamlConfigurationException([$"Included path '{relative}' must not use symbolic links."]);
            }
            return File.Exists(current) ? File.ReadAllText(current) : null;
        });
    }

    /// <summary>
    /// Compiles embedded resources named <c>resourcePrefix + relativePath</c>, for example prefix
    /// <c>My.App.Configuration.</c> with root <c>app.yaml</c> including <c>app/models/order.yaml</c>.
    /// </summary>
    public static FoundgineYamlCompilation CompileEmbedded(Assembly assembly, string resourcePrefix, string rootFile)
    {
        ArgumentNullException.ThrowIfNull(assembly);
        ArgumentNullException.ThrowIfNull(resourcePrefix);
        // MSBuild's %(RecursiveDir) uses '\' on Windows, so compare with '/' on both sides.
        var names = assembly.GetManifestResourceNames().ToDictionary(x => x.Replace('\\', '/'), x => x, StringComparer.Ordinal);
        return Compile(rootFile, relative =>
        {
            if (!names.TryGetValue(resourcePrefix + relative, out var name)) return null;
            using var reader = new StreamReader(assembly.GetManifestResourceStream(name)!);
            return reader.ReadToEnd();
        });
    }

    private static FoundgineYamlCompilation CompileDocument(JsonObject document)
    {
        var errors = Validate(document);
        if (errors.Count != 0)
            throw new FoundgineYamlConfigurationException(errors);

        var normalized = Normalize(document);
        var canonical = Canonicalize(normalized);
        var fingerprint = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
        var compilation = new FoundgineYamlCompilation(normalized, canonical, fingerprint);
        if (normalized["extensions"]?["foundgine.federation"] is not null)
            _ = FoundgineYamlFederationCompiler.Compile(compilation);
        return compilation;
    }

    /// <summary>Builds a host activation plan after selecting exactly one version of each logical model.</summary>
    public static FoundgineYamlActivationPlan CreateActivationPlan(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        var root = compilation.Document;
        var modelNodes = root["models"] as JsonArray ?? throw new InvalidOperationException("Validated YAML has no models.");
        var groups = modelNodes.OfType<JsonObject>().GroupBy(x => String(x["name"])!, StringComparer.OrdinalIgnoreCase);
        var selected = new List<FoundgineYamlModelBinding>();
        foreach (var group in groups)
        {
            var versions = group.ToArray();
            var requested = selectedVersions?.FirstOrDefault(x => string.Equals(x.Key, group.Key, StringComparison.OrdinalIgnoreCase)).Value;
            if (selectedVersions is not null && !selectedVersions.Keys.Any(x => string.Equals(x, group.Key, StringComparison.OrdinalIgnoreCase)))
                requested = null;
            JsonObject chosen;
            if (requested is null)
            {
                if (versions.Length != 1)
                    throw new FoundgineYamlConfigurationException([$"Model '{group.Key}' has {versions.Length} versions; select one explicitly."]);
                chosen = versions[0];
            }
            else
            {
                chosen = versions.SingleOrDefault(x => string.Equals(String(x["version"]), requested, StringComparison.OrdinalIgnoreCase))
                    ?? throw new FoundgineYamlConfigurationException([$"Model '{group.Key}' has no version '{requested}'."]);
            }

            var bound = IntegrationsOf(root, String(chosen["name"])!, String(chosen["version"])!);
            var source = bound.FirstOrDefault(x => String(x["kind"]) is "db" or "api");
            var db = source?["db"] as JsonObject;
            var api = source?["api"] as JsonObject;
            selected.Add(new FoundgineYamlModelBinding(
                String(chosen["name"])!, String(chosen["version"])!, String(source?["kind"]) ?? "workflow",
                db is not null ? new FoundgineYamlDatabaseBinding(String(db["connectionRef"])!, String(db["schema"]), String(db["table"])!,
                    db["key"] is JsonArray keys ? keys.Select(String).Where(x => x is not null).Cast<string>().ToArray() : Array.Empty<string>(),
                    db["propertyMappings"] is JsonObject mappings ? mappings.ToDictionary(x => x.Key, x => String(x.Value)!, StringComparer.Ordinal) : new Dictionary<string,string>()) : null,
                api is not null ? new FoundgineYamlApiBinding(String(api["domainRef"])!,
                    api["endpointRefs"] is JsonArray refs ? refs.Select(String).Where(x => x is not null).Cast<string>().ToArray() : Array.Empty<string>(),
                    String(api["authenticationRef"])) : null));
        }

        if (selectedVersions is not null)
            foreach (var requestedName in selectedVersions.Keys)
                if (!groups.Any(group => string.Equals(group.Key, requestedName, StringComparison.OrdinalIgnoreCase)))
                    throw new FoundgineYamlConfigurationException([$"Selected version references unknown model '{requestedName}'."]);

        var services = (root["services"] as JsonArray ?? []).OfType<JsonObject>()
            .Where(x => x.ContainsKey("kind")).Select(x =>
            new FoundgineYamlServiceRequirement(String(x["id"])!, String(x["kind"])!, String(x["contract"])!, String(x["contractVersion"])!)).ToArray();
        var authentication = (root["authentication"] as JsonArray ?? []).OfType<JsonObject>().Select(x =>
            new FoundgineYamlAuthenticationRequirement(String(x["id"])!, String(x["type"])!, String(x["credentialRef"])!)).ToArray();
        var httpDomains = root["extensions"]?["foundgine.http"]?["domains"] as JsonArray ?? new JsonArray();
        var endpoints = httpDomains.OfType<JsonObject>().SelectMany(domain =>
            (domain["endpoints"] as JsonArray ?? []).OfType<JsonObject>().Select(endpoint =>
                new FoundgineYamlEndpointRequirement(String(domain["id"])!, String(endpoint["id"])!, String(endpoint["method"])!, String(endpoint["path"])!))).ToArray();

        // Hooks belong to integrations; report those of every integration bound to a selected model version.
        var hooks = (root["integrations"] as JsonArray ?? []).OfType<JsonObject>().SelectMany(integration =>
            (integration["hooks"] as JsonArray ?? []).OfType<JsonObject>().Select(hook =>
                (Model: String(integration["model"]) ?? string.Empty, Hook: hook)))
            .Where(x => selected.Any(m => $"{m.Name}@{m.Version}" == x.Model))
            .Select(x => new FoundgineYamlHookRequirement(x.Model[..x.Model.IndexOf('@')], x.Model[(x.Model.IndexOf('@') + 1)..],
                String(x.Hook["id"])!, String(x.Hook["type"])!, String(x.Hook["serviceRef"]), String(x.Hook["endpointRef"]), String(x.Hook["workflowRef"])))
            .ToArray();

        return new FoundgineYamlActivationPlan(String(root["domain"]?["name"])!, String(root["domain"]?["version"])!,
            compilation.Fingerprint, selected.OrderBy(x => x.Name, StringComparer.Ordinal).ToArray(), services, authentication, endpoints, hooks);
    }

    /// <summary>Every integration bound to the model identity <c>name@version</c>, in document order.</summary>
    internal static JsonObject[] IntegrationsOf(JsonObject root, string name, string version) =>
        (root["integrations"] as JsonArray ?? []).OfType<JsonObject>()
            .Where(x => string.Equals(String(x["model"]), $"{name}@{version}", StringComparison.Ordinal)).ToArray();

    /// <summary>The db or api integration of a model, or null for a model bound only to a workflow.</summary>
    internal static JsonObject? DataSourceIntegration(JsonObject root, string name, string version) =>
        IntegrationsOf(root, name, version).FirstOrDefault(x => String(x["kind"]) is "db" or "api");

    private static readonly Regex ModelReference = new(@"\A[A-Za-z][A-Za-z0-9_]*@[A-Za-z0-9][A-Za-z0-9._+-]{0,63}\z", RegexOptions.CultureInvariant);
    private static readonly Regex IntegrationId = new(@"\A[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*\z", RegexOptions.CultureInvariant);

    internal static JsonObject ParseYaml(string yaml)
    {
        var stream = new YamlStream();
        using var reader = new StringReader(yaml);
        try { stream.Load(reader); }
        catch (Exception ex) { throw new FoundgineYamlConfigurationException([$"YAML parse error: {ex.Message}"]); }
        if (stream.Documents.Count != 1)
            throw new FoundgineYamlConfigurationException(["Exactly one YAML document is required."]);
        return ConvertNode(stream.Documents[0].RootNode) as JsonObject
            ?? throw new FoundgineYamlConfigurationException(["The YAML document root must be a mapping."]);
    }

    private static JsonNode? ConvertNode(YamlNode node) => node switch
    {
        YamlMappingNode mapping => ConvertMapping(mapping),
        YamlSequenceNode sequence => new JsonArray(sequence.Children.Select(ConvertNode).ToArray()),
        YamlScalarNode scalar => ConvertScalar(scalar),
        _ => throw new FoundgineYamlConfigurationException([$"Unsupported YAML node '{node.GetType().Name}'."])
    };

    private static JsonObject ConvertMapping(YamlMappingNode mapping)
    {
        var result = new JsonObject();
        foreach (var pair in mapping.Children)
        {
            if (pair.Key is not YamlScalarNode key || string.IsNullOrWhiteSpace(key.Value))
                throw new FoundgineYamlConfigurationException(["Mapping keys must be non-empty strings."]);
            if (result.ContainsKey(key.Value))
                throw new FoundgineYamlConfigurationException([$"Duplicate YAML mapping key '{key.Value}'."]);
            result[key.Value] = ConvertNode(pair.Value);
        }
        return result;
    }

    private static JsonNode? ConvertScalar(YamlScalarNode scalar)
    {
        var value = scalar.Value ?? string.Empty;
        var tag = scalar.Tag.ToString();
        var plain = scalar.Style == YamlDotNet.Core.ScalarStyle.Plain;
        if (tag.EndsWith(":null", StringComparison.Ordinal) || (plain && value is "null" or "Null" or "NULL" or "~")) return null;
        if (tag.EndsWith(":bool", StringComparison.Ordinal) || (plain && value is "true" or "false" or "True" or "False" or "TRUE" or "FALSE"))
            return JsonValue.Create(value.Equals("true", StringComparison.OrdinalIgnoreCase));
        if ((tag.EndsWith(":int", StringComparison.Ordinal) || plain) && int.TryParse(value, System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var intValue)) return JsonValue.Create(intValue);
        if ((tag.EndsWith(":int", StringComparison.Ordinal) || plain) && long.TryParse(value, System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var integer)) return JsonValue.Create(integer);
        if ((tag.EndsWith(":float", StringComparison.Ordinal) || plain) && double.TryParse(value, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var number)) return JsonValue.Create(number);
        return JsonValue.Create(value);
    }

    private static List<string> Validate(JsonObject root)
    {
        var errors = new List<string>();
        ValidateUnknownFields(root, errors);
        ValidateRequiredStructure(root, errors);
        if (Int(root["schemaVersion"]) != 1) errors.Add("schemaVersion must be 1.");
        var domain = root["domain"] as JsonObject;
        if (domain is null) errors.Add("domain is required and must be an object.");
        else
        {
            RequireString(domain, "name", "domain", errors);
            RequireString(domain, "namespace", "domain", errors);
            RequireString(domain, "version", "domain", errors);
        }

        var models = root["models"] as JsonArray;
        if (models is null || models.Count == 0) errors.Add("models must contain at least one model.");
        ValidateAuthorization(root["authorization"] as JsonObject, models, errors);
        var services = Index(root["services"] as JsonArray, "service", errors);
        var authentication = Index(root["authentication"] as JsonArray, "authentication", errors);
        var workflows = Index(root["workflows"] as JsonArray, "workflow", errors);
        var extensionEndpoints = new HashSet<string>(StringComparer.Ordinal);
        var extensionDomainIds = new HashSet<string>(StringComparer.Ordinal);
        var endpointDomains = new Dictionary<string, string>(StringComparer.Ordinal);
        if (root["extensions"] is JsonObject extensions && extensions["foundgine.http"] is JsonObject http && http["domains"] is JsonArray apiDomains)
        {
            foreach (var apiDomain in apiDomains.OfType<JsonObject>())
            {
                var apiDomainId = String(apiDomain["id"]);
                if (apiDomainId is not null && !extensionDomainIds.Add(apiDomainId)) errors.Add($"Duplicate HTTP domain id '{apiDomainId}'.");
                RequireString(apiDomain, "baseUrlRef", $"HTTP domain '{apiDomainId}'.", errors);
                var domainAuth = String(apiDomain["authenticationRef"]);
                if (domainAuth is not null && !authentication.Contains(domainAuth))
                    errors.Add($"HTTP domain '{String(apiDomain["id"])}' references unknown authentication '{domainAuth}'.");
                foreach (var endpoint in (apiDomain["endpoints"] as JsonArray ?? []).OfType<JsonObject>())
                    if (String(endpoint["id"]) is { } endpointId)
                    {
                        if (!extensionEndpoints.Add(endpointId)) errors.Add($"Duplicate HTTP endpoint id '{endpointId}'.");
                        else if (apiDomainId is not null) endpointDomains[endpointId] = apiDomainId;
                        var method = String(endpoint["method"]);
                        if (method is not ("GET" or "POST" or "PUT" or "PATCH" or "DELETE"))
                            errors.Add($"HTTP endpoint '{endpointId}' has unsupported method '{method}'.");
                        var path = String(endpoint["path"]);
                        if (path is null || !path.StartsWith("/", StringComparison.Ordinal) || path.StartsWith("//", StringComparison.Ordinal))
                            errors.Add($"HTTP endpoint '{endpointId}' path must be a relative path beginning with one '/'.");
                        ValidateStringMap(endpoint["query"], $"HTTP endpoint '{endpointId}'.query", errors);
                        ValidateStringMap(endpoint["headers"], $"HTTP endpoint '{endpointId}'.headers", errors);
                    }
            }
        }

        var identities = new HashSet<string>(StringComparer.Ordinal);
        var modelNames = new HashSet<string>(StringComparer.Ordinal);
        var modelOperations = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal);
        foreach (var model in models?.OfType<JsonObject>() ?? [])
        {
            var name = String(model["name"]);
            var version = String(model["version"]);
            if (name is null) { errors.Add("Each model requires a name."); continue; }
            if (version is null) errors.Add($"Model '{name}' requires a version.");
            var identity = $"{name}@{version}";
            if (!identities.Add(identity)) errors.Add($"Duplicate model identity '{identity}'.");
            modelNames.Add(name);

            var properties = new HashSet<string>(StringComparer.Ordinal);
            foreach (var property in (model["properties"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var propertyName = String(property["name"]);
                if (propertyName is null) errors.Add($"Model '{name}' contains a property without a name.");
                else if (!properties.Add(propertyName)) errors.Add($"Model '{name}' contains duplicate property '{propertyName}'.");
            }

            // A model declares what it can do; how it is executed belongs to an integration.
            var operationIds = new HashSet<string>(StringComparer.Ordinal);
            foreach (var operation in (model["operations"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var operationId = String(operation["id"]);
                if (operationId is not null && !operationIds.Add(operationId))
                    errors.Add($"Model '{identity}' declares operation '{operationId}' more than once.");
                foreach (var claim in (operation["requiredClaims"] as JsonArray ?? []))
                    if (String(claim) is null) errors.Add($"Operation '{operationId}' has an invalid required claim.");
            }
            modelOperations.TryAdd(identity, operationIds);
        }

        ValidateIntegrations(root, modelOperations, services, authentication, workflows,
            extensionEndpoints, extensionDomainIds, endpointDomains, errors);

        foreach (var model in models?.OfType<JsonObject>() ?? [])
        {
            var name = String(model["name"]) ?? "<unnamed>";
            foreach (var relationship in ((model["semantic"] as JsonObject)?["relationships"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var target = String(relationship["target"]);
                if (target is null || !modelNames.Contains(target)) errors.Add($"Relationship '{String(relationship["name"])}' on '{name}' targets unknown model '{target}'.");
                var sourceProperty = String(relationship["sourceProperty"]);
                var targetProperty = String(relationship["targetProperty"]);
                if (sourceProperty is null || targetProperty is null) errors.Add($"Relationship '{String(relationship["name"])}' on '{name}' requires sourceProperty and targetProperty in v1.");
                else
                {
                    var sourceProperties = (model["properties"] as JsonArray ?? []).OfType<JsonObject>().Select(p => String(p["name"])).ToHashSet(StringComparer.Ordinal);
                    var targetModels = (models?.OfType<JsonObject>() ?? []).Where(m => String(m["name"]) == target).ToArray();
                    // The target version is selected at activation, so every declared version must
                    // satisfy the join: same target property, same type.
                    var targetMatches = targetModels.Select(m => (m["properties"] as JsonArray ?? []).OfType<JsonObject>()
                        .FirstOrDefault(p => String(p["name"]) == targetProperty)).ToArray();
                    if (!sourceProperties.Contains(sourceProperty)) errors.Add($"Relationship '{String(relationship["name"])}' source property '{sourceProperty}' does not exist on '{name}'.");
                    if (targetMatches.Length == 0 || targetMatches.Any(p => p is null))
                        errors.Add($"Relationship '{String(relationship["name"])}' target property '{targetProperty}' does not exist on every version of '{target}'.");
                    if (targetMatches.Where(p => p is not null).Select(p => String(p!["type"])).Distinct().Count() > 1)
                        errors.Add($"Relationship '{String(relationship["name"])}' target property '{targetProperty}' has different types across versions of '{target}'.");
                }
            }
        }

        ValidateAssets(root, errors);
        FoundgineYamlPlatformValidator.Validate(root, errors);
        ValidateMappings(root["mappings"] as JsonArray, root["services"] as JsonArray, errors);
        ValidateWorkflowServices(root["workflows"] as JsonArray, services, errors);
        ValidateCredentialReferences(root["authentication"] as JsonArray, errors);
        ValidateNoInlineSecrets(root, "$", errors);
        return errors;
    }



    /// <summary>
    /// Integrations bind models to providers. Each one names exactly one model identity and owns the source block,
    /// hooks and per-operation execution policy; the model itself stays a pure contract.
    /// </summary>
    private static void ValidateIntegrations(JsonObject root, Dictionary<string, HashSet<string>> modelOperations,
        HashSet<string> services, HashSet<string> authentication, HashSet<string> workflows,
        HashSet<string> endpoints, HashSet<string> domains, Dictionary<string, string> endpointDomains, List<string> errors)
    {
        var seenIds = new HashSet<string>(StringComparer.Ordinal);
        var kindsByModel = modelOperations.Keys.ToDictionary(x => x, _ => new List<string>(), StringComparer.Ordinal);
        foreach (var integration in (root["integrations"] as JsonArray ?? []).OfType<JsonObject>())
        {
            var id = String(integration["id"]);
            var label = id ?? "<unnamed>";
            if (id is null) errors.Add("Each integration requires an id.");
            else
            {
                if (!seenIds.Add(id)) errors.Add($"Duplicate integration id '{id}'.");
                if (id.Length > 128 || !IntegrationId.IsMatch(id))
                    errors.Add($"Integration id '{id}' must use lowercase letters, digits, '.' and '-'.");
            }
            var kind = String(integration["kind"]);
            if (kind is not ("db" or "api" or "workflow"))
            {
                errors.Add($"Integration '{label}' must declare kind 'db', 'api' or 'workflow'.");
                continue;
            }
            if (integration[kind] is not JsonObject) errors.Add($"Integration '{label}' of kind '{kind}' requires a '{kind}' block.");
            var stray = new[] { "db", "api", "workflow" }.Where(other => other != kind && integration.ContainsKey(other)).ToArray();
            if (stray.Length > 0) errors.Add($"Integration '{label}' of kind '{kind}' must not declare {string.Join(", ", stray)}.");

            var target = String(integration["model"]);
            if (target is null || !ModelReference.IsMatch(target))
            {
                errors.Add($"Integration '{label}' model must be a 'Name@version' reference.");
                continue;
            }
            if (!modelOperations.TryGetValue(target, out var operationIds))
            {
                errors.Add($"Integration '{label}' references unknown model '{target}'.");
                continue;
            }
            kindsByModel[target].Add(kind);

            if (integration["db"] is JsonObject db)
            {
                RequireString(db, "connectionRef", $"integration '{label}'.db", errors);
                RequireString(db, "table", $"integration '{label}'.db", errors);
                ValidateDbStorage(db, label, modelOperations.Keys, errors);
            }
            string? domainRef = null;
            if (integration["api"] is JsonObject api)
            {
                RequireString(api, "domainRef", $"integration '{label}'.api", errors);
                domainRef = String(api["domainRef"]);
                if (domainRef is not null && !domains.Contains(domainRef)) errors.Add($"Integration '{label}' references unknown HTTP domain '{domainRef}'.");
                if (api["endpointRefs"] is not JsonArray refs || refs.Count == 0)
                    errors.Add($"Integration '{label}' API source requires endpointRefs.");
                else foreach (var endpointRef in refs.Select(String).Where(x => x is not null))
                {
                    if (!endpoints.Contains(endpointRef!)) errors.Add($"Integration '{label}' references unknown HTTP endpoint '{endpointRef}'.");
                    else if (domainRef is not null && endpointDomains.TryGetValue(endpointRef!, out var endpointDomain) && endpointDomain != domainRef)
                        errors.Add($"Integration '{label}' endpoint '{endpointRef}' belongs to HTTP domain '{endpointDomain}', not '{domainRef}'.");
                }
                var authRef = String(api["authenticationRef"]);
                if (authRef is not null && !authentication.Contains(authRef)) errors.Add($"Integration '{label}' references unknown authentication '{authRef}'.");
            }
            if (integration["workflow"] is JsonObject workflow)
            {
                RequireString(workflow, "workflowRef", $"integration '{label}'.workflow", errors);
                RequireString(workflow, "taskQueue", $"integration '{label}'.workflow", errors);
                var workflowRef = String(workflow["workflowRef"]);
                if (workflowRef is not null && !workflows.Contains(workflowRef)) errors.Add($"Integration '{label}' references unknown workflow '{workflowRef}'.");
            }

            var hookIds = new HashSet<string>(StringComparer.Ordinal);
            foreach (var hook in (integration["hooks"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var hookId = String(hook["id"]);
                if (hookId is not null && !hookIds.Add(hookId)) errors.Add($"Integration '{label}' declares hook '{hookId}' more than once.");
                var hookType = String(hook["type"]);
                var serviceRef = String(hook["serviceRef"]);
                var hookEndpoint = String(hook["endpointRef"]);
                var hookWorkflow = String(hook["workflowRef"]);
                if (hookType == "custom" && serviceRef is null) errors.Add($"Custom hook '{hookId}' of integration '{label}' must reference a registered service.");
                if (hookType == "custom" && hookEndpoint is not null) errors.Add($"Custom hook '{hookId}' of integration '{label}' must not use endpointRef.");
                if (hookType == "api" && (hookEndpoint is null || !endpoints.Contains(hookEndpoint))) errors.Add($"API hook '{hookId}' of integration '{label}' must reference a declared endpoint.");
                if (hookType == "workflow" && (hookWorkflow is null || !workflows.Contains(hookWorkflow))) errors.Add($"Workflow hook '{hookId}' of integration '{label}' must reference a declared workflow.");
                if (serviceRef is not null && !services.Contains(serviceRef)) errors.Add($"Hook '{hookId}' of integration '{label}' references unknown service '{serviceRef}'.");
                if (hookType != "api" && hookEndpoint is not null && !endpoints.Contains(hookEndpoint)) errors.Add($"Hook '{hookId}' of integration '{label}' references unknown endpoint '{hookEndpoint}'.");
                if (hookType != "workflow" && hookWorkflow is not null && !workflows.Contains(hookWorkflow)) errors.Add($"Hook '{hookId}' of integration '{label}' references unknown workflow '{hookWorkflow}'.");
            }

            if (integration["operations"] is { } operationsNode)
            {
                if (operationsNode is not JsonObject policies) errors.Add($"Integration '{label}' operations must be a mapping of operation id to policy.");
                else foreach (var (operationId, policyNode) in policies)
                {
                    if (!operationIds.Contains(operationId))
                        errors.Add($"Integration '{label}' configures operation '{operationId}' which model '{target}' does not declare.");
                    if (policyNode is not JsonObject policy) { errors.Add($"Integration '{label}' operation '{operationId}' must be a mapping."); continue; }
                    var endpointRef = String(policy["endpointRef"]);
                    if (endpointRef is not null)
                    {
                        if (!endpoints.Contains(endpointRef)) errors.Add($"Integration '{label}' operation '{operationId}' references unknown endpoint '{endpointRef}'.");
                        else if (domainRef is not null && endpointDomains.TryGetValue(endpointRef, out var operationDomain) && operationDomain != domainRef)
                            errors.Add($"Integration '{label}' operation '{operationId}' endpoint '{endpointRef}' belongs to HTTP domain '{operationDomain}', not '{domainRef}'.");
                    }
                    foreach (var hookRef in (policy["hookRefs"] as JsonArray ?? []).Select(String).Where(x => x is not null))
                        if (!hookIds.Contains(hookRef!)) errors.Add($"Integration '{label}' operation '{operationId}' references unknown hook '{hookRef}'.");
                }
            }
        }

        foreach (var (identity, kinds) in kindsByModel)
        {
            if (kinds.Count == 0) errors.Add($"Model '{identity}' has no integration.");
            if (kinds.Count != kinds.Distinct().Count()) errors.Add($"Model '{identity}' has more than one integration of the same kind.");
            if (kinds.Count(x => x is "db" or "api") > 1) errors.Add($"Model '{identity}' must have at most one data-source integration (db or api).");
        }
    }

    /// <summary>
    /// Database assets are optional. Once any is declared, every integrations[].db.connectionRef
    /// must name one, so a misspelt reference fails at compile time.
    /// </summary>
    private static void ValidateAssets(JsonObject root, List<string> errors)
    {
        if (!root.ContainsKey("assets")) return;
        if (root["assets"] is not JsonArray { Count: > 0 } assets)
        {
            errors.Add("assets must be a non-empty list when declared.");
            return;
        }
        var ids = Index(assets, "asset", errors);
        foreach (var asset in assets.OfType<JsonObject>())
        {
            var id = String(asset["id"]);
            if (String(asset["kind"]) is not ("postgres" or "sqlserver"))
                errors.Add($"Asset '{id}' must declare kind 'postgres' or 'sqlserver'.");
            var reference = String(asset["connectionStringRef"]);
            if (reference is null || !System.Text.RegularExpressions.Regex.IsMatch(reference, @"\Asecrets/[A-Za-z0-9._/-]+\z"))
                errors.Add($"Asset '{id}' connectionStringRef must be a host-owned reference such as 'secrets/name'.");
        }
        foreach (var integration in (root["integrations"] as JsonArray ?? []).OfType<JsonObject>())
        {
            var reference = String((integration["db"] as JsonObject)?["connectionRef"]);
            if (reference is not null && !ids.Contains(reference))
                errors.Add($"Integration '{String(integration["id"])}' references unknown asset '{reference}'.");
        }
    }

    private static void ValidateRequiredStructure(JsonObject root, List<string> errors)
    {
        var scalarTypes = new HashSet<string>(StringComparer.Ordinal)
        { "string", "boolean", "int32", "int64", "decimal", "float32", "float64", "uuid", "date", "time", "datetime", "binary", "object", "array" };
        foreach (var model in root["models"] as JsonArray ?? [])
        {
            if (model is not JsonObject obj) { errors.Add("Each models entry must be an object."); continue; }
            foreach (var required in new[] { "name", "version" }) RequireString(obj, required, "models[]", errors);
            if (obj["properties"] is not JsonArray properties) errors.Add($"Model '{String(obj["name"])}' requires a properties array.");
            else foreach (var property in properties.OfType<JsonObject>())
            {
                RequireString(property, "name", "models[].properties[]", errors);
                if (property.ContainsKey("semantic") && (property["semantic"] is not JsonValue semanticFlag || !semanticFlag.TryGetValue<bool>(out _)))
                    errors.Add($"Property '{String(property["name"])}' on model '{String(obj["name"])}' semantic must be a boolean.");
                if (property.ContainsKey("required") && (property["required"] is not JsonValue requiredFlag || !requiredFlag.TryGetValue<bool>(out _)))
                    errors.Add($"Property '{String(property["name"])}' on model '{String(obj["name"])}' required must be a boolean.");
                if (property["capabilities"] is JsonArray capabilities)
                {
                    var allowed = new HashSet<string>(new[] { "Default", "Filterable", "Sortable", "Selectable", "Aggregatable", "Writable", "Computed", "Sensitive", "Deprecated" }, StringComparer.OrdinalIgnoreCase);
                    foreach (var capability in capabilities.Select(String))
                        if (capability is null || !allowed.Contains(capability)) errors.Add($"Property '{String(property["name"])}' on model '{String(obj["name"])}' has unknown capability '{capability}'.");
                }
                else if (property.ContainsKey("capabilities")) errors.Add($"Property '{String(property["name"])}' capabilities must be a list.");
                var propertyAliases = (property["aliases"] as JsonArray ?? []).Select(String).Where(x => x is not null).ToHashSet(StringComparer.OrdinalIgnoreCase);
                if (property.ContainsKey("aliasWeights") && property["aliasWeights"] is not JsonObject)
                    errors.Add($"Property '{String(property["name"])}' aliasWeights must be an object.");
                if (property["aliasWeights"] is JsonObject propertyAliasWeights)
                    foreach (var (alias, value) in propertyAliasWeights)
                    {
                        if (propertyAliases.Contains(alias)) errors.Add($"Field alias '{alias}' on '{String(obj["name"])}.{String(property["name"])}' is declared in both aliases and aliasWeights.");
                        if (value is not JsonValue weightNode || !weightNode.TryGetValue<int>(out var weight) || weight is < 1 or > 100)
                            errors.Add($"Field alias weight for '{alias}' on '{String(obj["name"])}.{String(property["name"])}' must be an integer from 1 to 100.");
                    }
                if (property["constraints"] is JsonArray constraints)
                {
                    foreach (var constraint in constraints.OfType<JsonObject>())
                    {
                        var kind = String(constraint["kind"]);
                        if (kind is not ("pattern" or "range" or "temporal" or "currency" or "countryCode")) errors.Add($"Property '{String(property["name"])}' has unsupported constraint kind '{kind}'.");
                        if (kind == "pattern" && String(constraint["value"]) is null) errors.Add($"Pattern constraint on '{String(property["name"])}' requires value.");
                        if (kind == "range" && constraint["minimum"] is null && constraint["maximum"] is null) errors.Add($"Range constraint on '{String(property["name"])}' requires minimum or maximum.");
                    }
                }
                else if (property.ContainsKey("constraints")) errors.Add($"Property '{String(property["name"])}' constraints must be a list.");
                var type = String(property["type"]);
                if (type is null || !scalarTypes.Contains(type)) errors.Add($"Property '{String(property["name"])}' has an unsupported or missing scalar type '{type}'.");
            }
            foreach (var operation in obj["operations"] as JsonArray ?? [])
            {
                if (operation is not JsonObject op) continue;
                RequireString(op, "id", "models[].operations[]", errors); RequireString(op, "type", "models[].operations[]", errors);
                if (String(op["type"]) is { } operationType && operationType is not ("read" or "query" or "create" or "update" or "delete" or "execute"))
                    errors.Add($"Operation '{String(op["id"])}' has unsupported type '{operationType}'.");
            }
            foreach (var relationship in ((obj["semantic"] as JsonObject)?["relationships"] as JsonArray ?? []))
            {
                if (relationship is not JsonObject relation) continue;
                RequireString(relation, "name", "models[].semantic.relationships[]", errors);
                RequireString(relation, "target", "models[].semantic.relationships[]", errors);
                RequireString(relation, "cardinality", "models[].semantic.relationships[]", errors);
                if (relation.ContainsKey("sourceProperty")) RequireString(relation, "sourceProperty", "models[].semantic.relationships[]", errors);
                if (relation.ContainsKey("targetProperty")) RequireString(relation, "targetProperty", "models[].semantic.relationships[]", errors);
                var relationshipAliases = (relation["aliases"] as JsonArray ?? []).Select(String).Where(x => x is not null).ToHashSet(StringComparer.OrdinalIgnoreCase);
                if (relation.ContainsKey("aliasWeights") && relation["aliasWeights"] is not JsonObject)
                    errors.Add($"Relationship '{String(obj["name"])}.{String(relation["name"])}' aliasWeights must be an object.");
                if (relation["aliasWeights"] is JsonObject relationshipWeights)
                    foreach (var (alias, value) in relationshipWeights)
                    {
                        if (relationshipAliases.Contains(alias)) errors.Add($"Relationship alias '{alias}' on '{String(obj["name"])}.{String(relation["name"])}' is declared in both aliases and aliasWeights.");
                        if (value is not JsonValue weightNode || !weightNode.TryGetValue<int>(out var weight) || weight is < 1 or > 100)
                            errors.Add($"Relationship alias weight for '{alias}' on '{String(obj["name"])}.{String(relation["name"])}' must be an integer from 1 to 100.");
                    }
            }
            var semantic = obj["semantic"] as JsonObject;
            if (semantic?["dimensions"] is JsonArray dimensions)
            {
                var propertyNames = (obj["properties"] as JsonArray ?? []).OfType<JsonObject>().Select(x => String(x["name"])!).ToHashSet(StringComparer.OrdinalIgnoreCase);
                foreach (var dimension in dimensions.Select(String))
                    if (dimension is null || !propertyNames.Contains(dimension)) errors.Add($"Model '{String(obj["name"])}' declares unknown semantic dimension '{dimension}'.");
            }
            else if (semantic?.ContainsKey("dimensions") == true) errors.Add($"Model '{String(obj["name"])}' semantic.dimensions must be a list.");
            if (semantic?["dimensionNames"] is JsonObject dimensionNames)
            {
                foreach (var (member, dimensionName) in dimensionNames)
                {
                    if (!((semantic["dimensions"] as JsonArray ?? []).Select(String).Contains(member, StringComparer.OrdinalIgnoreCase)))
                        errors.Add($"Model '{String(obj["name"])}' dimensionNames references '{member}', which is not listed in dimensions.");
                    if (String(dimensionName) is null) errors.Add($"Model '{String(obj["name"])}' dimensionNames.{member} must be a non-empty string.");
                }
            }
            else if (semantic?.ContainsKey("dimensionNames") == true) errors.Add($"Model '{String(obj["name"])}' semantic.dimensionNames must be an object.");
            if (semantic?["fieldNaming"] is JsonValue fieldNaming && String(fieldNaming) is { } naming && naming is not ("AsDeclared" or "PascalCase"))
                errors.Add($"Model '{String(obj["name"])}' has unsupported semantic.fieldNaming '{naming}'.");
            if (semantic?["minimumAliasWeight"] is JsonValue minimumWeightNode && (!minimumWeightNode.TryGetValue<int>(out var minimumWeight) || minimumWeight is < 1 or > 100))
                errors.Add($"Model '{String(obj["name"])}' semantic.minimumAliasWeight must be an integer from 1 to 100.");
            if (semantic?["event"] is JsonObject eventDefinition && eventDefinition["occurredAt"] is JsonValue occurredAtNode)
            {
                var occurredAt = String(occurredAtNode);
                var names = (obj["properties"] as JsonArray ?? []).OfType<JsonObject>().Select(x => String(x["name"])).ToHashSet(StringComparer.OrdinalIgnoreCase);
                if (occurredAt is null || !names.Contains(occurredAt)) errors.Add($"Model '{String(obj["name"])}' event occurredAt references unknown property '{occurredAt}'.");
            }
            var plainAliases = (semantic?["aliases"] as JsonArray ?? []).Select(String).Where(x => x is not null).ToHashSet(StringComparer.OrdinalIgnoreCase);
            if (semantic?.ContainsKey("aliasWeights") == true && semantic["aliasWeights"] is not JsonObject)
                errors.Add($"Model '{String(obj["name"])}' semantic.aliasWeights must be an object.");
            if (semantic?["aliasWeights"] is JsonObject aliasWeights)
                foreach (var (alias, value) in aliasWeights)
                {
                    if (plainAliases.Contains(alias)) errors.Add($"Alias '{alias}' on model '{String(obj["name"])}' is declared in both aliases and aliasWeights.");
                    if (value is not JsonValue weightNode || !weightNode.TryGetValue<int>(out var weight) || weight is < 1 or > 100)
                        errors.Add($"Alias weight for '{alias}' on model '{String(obj["name"])}' must be an integer from 1 to 100.");
                }
        }
        if (root["integrations"] is not JsonArray integrationNodes) errors.Add("integrations is required and must be a list.");
        else foreach (var node in integrationNodes)
        {
            if (node is not JsonObject integration) { errors.Add("Each integrations entry must be an object."); continue; }
            foreach (var required in new[] { "id", "kind", "model" }) RequireString(integration, required, "integrations[]", errors);
            foreach (var hook in integration["hooks"] as JsonArray ?? [])
            {
                if (hook is not JsonObject hookObject) continue;
                RequireString(hookObject, "id", "integrations[].hooks[]", errors); RequireString(hookObject, "type", "integrations[].hooks[]", errors);
                if (String(hookObject["type"]) is { } hookType && hookType is not ("api" or "custom" or "workflow" or "mcp"))
                    errors.Add($"Hook '{String(hookObject["id"])}' has unsupported type '{hookType}'.");
            }
        }
        foreach (var service in root["services"] as JsonArray ?? [])
            if (service is JsonObject obj)
                // A service without 'kind' is a platform service (persistence, events, composition).
                foreach (var field in obj.ContainsKey("kind") ? new[] { "id", "kind", "contract", "contractVersion" } : ["id"])
                    RequireString(obj, field, "services[]", errors);
        foreach (var auth in root["authentication"] as JsonArray ?? [])
            if (auth is JsonObject obj) foreach (var field in new[] { "id", "type", "credentialRef" }) RequireString(obj, field, "authentication[]", errors);
        foreach (var workflow in root["workflows"] as JsonArray ?? [])
            if (workflow is JsonObject obj) foreach (var field in new[] { "id", "engine", "workflowType" }) RequireString(obj, field, "workflows[]", errors);
        foreach (var mapping in root["mappings"] as JsonArray ?? [])
            if (mapping is JsonObject obj) foreach (var field in new[] { "id", "kind", "source", "target" }) RequireString(obj, field, "mappings[]", errors);
        if (root["extensions"] is JsonObject extensions && extensions["foundgine.http"] is JsonObject http)
            foreach (var apiDomain in http["domains"] as JsonArray ?? [])
            {
                if (apiDomain is not JsonObject domain) continue;
                RequireString(domain, "id", "extensions.foundgine.http.domains[]", errors);
                RequireString(domain, "baseUrlRef", "extensions.foundgine.http.domains[]", errors);
                foreach (var endpoint in domain["endpoints"] as JsonArray ?? [])
                    if (endpoint is JsonObject endpointObject) foreach (var field in new[] { "id", "method", "path" }) RequireString(endpointObject, field, "extensions.foundgine.http.endpoints[]", errors);
            }
    }

    private static void ValidateMappings(JsonArray? mappings, JsonArray? services, List<string> errors)
    {
        var serviceKinds = new Dictionary<string, string?>(StringComparer.Ordinal);
        foreach (var service in services?.OfType<JsonObject>() ?? [])
            if (String(service["id"]) is { } id && !serviceKinds.ContainsKey(id))
                serviceKinds.Add(id, String(service["kind"]));
        foreach (var mapping in mappings?.OfType<JsonObject>() ?? [])
        {
            var transform = String(mapping["transformRef"]);
            if (transform is not null && (!serviceKinds.TryGetValue(transform, out var kind) || kind != "transformation"))
                errors.Add($"Mapping '{String(mapping["id"])}' references missing or non-transformation service '{transform}'.");
        }
    }


    private static void ValidateWorkflowServices(JsonArray? workflows, HashSet<string> services, List<string> errors)
    {
        foreach (var workflow in workflows?.OfType<JsonObject>() ?? [])
            foreach (var serviceRef in (workflow["activityServiceRefs"] as JsonArray ?? []).Select(String).Where(id => id is not null))
                if (!services.Contains(serviceRef!)) errors.Add($"Workflow '{String(workflow["id"])}' references unknown activity service '{serviceRef}'.");
    }

    private static void ValidateStringMap(JsonNode? node, string path, List<string> errors)
    {
        if (node is null) return;
        if (node is not JsonObject map) { errors.Add($"{path} must be a mapping of string values."); return; }
        foreach (var pair in map)
            if (String(pair.Value) is null) errors.Add($"{path}.{pair.Key} must be a non-empty string.");
    }

    private static void ValidateCredentialReferences(JsonArray? authentication, List<string> errors)
    {
        foreach (var item in authentication?.OfType<JsonObject>() ?? [])
        {
            var reference = String(item["credentialRef"]);
            if (reference is not null && (reference.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)
                || reference.Contains("eyJ", StringComparison.Ordinal) || reference.Contains("-----BEGIN", StringComparison.Ordinal)))
                errors.Add($"Authentication '{String(item["id"])}' credentialRef must be a host-owned reference, not credential material.");
        }
    }

    private static void ValidateAuthorization(JsonObject? authorization, JsonArray? models, List<string> errors)
    {
        if (authorization is null) return;
        if (Int(authorization["schemaVersion"]) != 1) errors.Add("authorization.schemaVersion must be 1.");
        var actor = authorization["actor"] as JsonObject;
        if (actor is null) errors.Add("authorization.actor is required.");
        else
        {
            RequireString(actor, "type", "authorization.actor", errors);
            if (actor["claims"] is JsonObject claims)
            {
                foreach (var (member, claim) in claims)
                    if (string.IsNullOrWhiteSpace(member) || String(claim) is null)
                        errors.Add("authorization.actor.claims must map actor members to claim names.");
            }
            else errors.Add("authorization.actor.claims must be an object.");
        }
        if (String(authorization["default"]) is { } defaultPolicy && defaultPolicy != "deny")
            errors.Add("authorization.default must be 'deny'.");
        if (authorization["claimScopes"] is JsonArray scopes)
            foreach (var scope in scopes.OfType<JsonObject>())
            {
                RequireString(scope, "entity", "authorization.claimScopes[]", errors);
                RequireString(scope, "claim", "authorization.claimScopes[]", errors);
                RequireString(scope, "member", "authorization.claimScopes[]", errors);
                var entity = String(scope["entity"]);
                if (entity is not null && !(models ?? []).OfType<JsonObject>().Any(x => string.Equals(String(x["name"]), entity, StringComparison.OrdinalIgnoreCase)))
                    errors.Add($"Authorization claim scope references unknown entity '{entity}'.");
            }
        else if (authorization.ContainsKey("claimScopes")) errors.Add("authorization.claimScopes must be a list.");
        var roles = authorization["roles"] as JsonObject;
        if (roles is null || roles.Count == 0) { errors.Add("authorization.roles must be a non-empty mapping."); return; }
        var knownEntities = (models ?? []).OfType<JsonObject>().Select(x => String(x["name"])!).ToHashSet(StringComparer.OrdinalIgnoreCase);
        foreach (var (roleName, roleNode) in roles)
        {
            if (roleNode is not JsonObject role) { errors.Add($"Authorization role '{roleName}' must be an object."); continue; }
            foreach (var section in new[] { "read", "create", "update", "delete" })
            {
                if (role[section] is JsonObject entityRules)
                {
                    foreach (var (entityName, ruleNode) in entityRules)
                    {
                        if (!knownEntities.Contains(entityName)) errors.Add($"Authorization role '{roleName}' references unknown entity '{entityName}'.");
                        if (ruleNode is not JsonObject) errors.Add($"Authorization role '{roleName}' {section}.{entityName} must be an object.");
                    }
                }
                else if (role[section] is JsonArray entityList)
                {
                    foreach (var entityName in entityList.Select(String))
                        if (entityName is null || !knownEntities.Contains(entityName)) errors.Add($"Authorization role '{roleName}' {section} references unknown entity '{entityName}'.");
                }
                else if (role.ContainsKey(section)) errors.Add($"Authorization role '{roleName}' {section} must be a mapping or list.");
            }
            foreach (var section in new[] { "relationshipRead", "relationshipWrite", "fieldWrite", "capabilities" })
                if (role.ContainsKey(section) && role[section] is not JsonObject) errors.Add($"Authorization role '{roleName}' {section} must be a mapping.");
        }
    }

    private static void ValidateUnknownFields(JsonObject root, List<string> errors)
    {
        Check(root, "$", errors, "schemaVersion", "domain", "models", "integrations", "services", "authentication", "workflows", "mappings", "extensions", "assets", "authorization");
        foreach (var asset in root["assets"] as JsonArray ?? [])
            Check(asset as JsonObject, "assets[]", errors, "id", "kind", "connectionStringRef");
        Check(root["domain"] as JsonObject, "domain", errors, "name", "namespace", "version", "description");
        var authorization = root["authorization"] as JsonObject;
        Check(authorization, "authorization", errors, "schemaVersion", "actor", "default", "readOnlyWhen", "claimScopes", "claimValidation", "roles");
        Check(authorization?["actor"] as JsonObject, "authorization.actor", errors, "type", "claims");
        Check(authorization?["readOnlyWhen"] as JsonObject, "authorization.readOnlyWhen", errors, "scope");
        Check(authorization?["claimValidation"] as JsonObject, "authorization.claimValidation", errors, "reservedIdentity", "hostileClaims", "validators", "evidenceExpiry");
        var claimValidators = authorization?["claimValidation"]?["validators"] as JsonObject;
        Check(claimValidators, "authorization.claimValidation.validators", errors, "scope", "max_rows", "not_after");
        Check(claimValidators?["scope"] as JsonObject, "authorization.claimValidation.validators.scope", errors, "type", "oneOf");
        Check(claimValidators?["max_rows"] as JsonObject, "authorization.claimValidation.validators.max_rows", errors, "type", "minimum", "maximum");
        Check(claimValidators?["not_after"] as JsonObject, "authorization.claimValidation.validators.not_after", errors, "type");
        Check(authorization?["claimValidation"]?["evidenceExpiry"] as JsonObject, "authorization.claimValidation.evidenceExpiry", errors, "claim", "maximumAgeDays");
        foreach (var scope in authorization?["claimScopes"] as JsonArray ?? []) Check(scope as JsonObject, "authorization.claimScopes[]", errors, "entity", "claim", "member");
        if (authorization?["roles"] is JsonObject authorizationRoles)
            foreach (var (roleName, roleNode) in authorizationRoles)
            {
                var role = roleNode as JsonObject;
                Check(role, $"authorization.roles.{roleName}", errors, "read", "create", "update", "delete", "relationshipRead", "relationshipWrite", "fieldWrite", "capabilities");
                foreach (var section in new[] { "read", "create", "update", "delete" })
                    if (role?[section] is JsonObject grants)
                        foreach (var (entityName, grant) in grants)
                            Check(grant as JsonObject, $"authorization.roles.{roleName}.{section}.{entityName}", errors, "rowFilter", "excludeFields");
            }
        foreach (var item in root["models"] as JsonArray ?? [])
        {
            Check(item as JsonObject, "models[]", errors, "name", "version", "contractVersion", "description", "properties", "semantic", "operations", "security", "type", "ownership");
            foreach (var property in item?["properties"] as JsonArray ?? [])
            {
                Check(property as JsonObject, "models[].properties[]", errors, "name", "type", "nullable", "required", "description", "format", "itemType", "default", "classification", "semantic", "aliases", "aliasWeights", "capabilities", "constraints", "references");
                foreach (var constraint in property?["constraints"] as JsonArray ?? [])
                    Check(constraint as JsonObject, "models[].properties[].constraints[]", errors, "kind", "value", "minimum", "maximum");
            }
            Check(item?["ownership"] as JsonObject, "models[].ownership", errors, "service");
            var semantic = item?["semantic"] as JsonObject;
            Check(semantic, "models[].semantic", errors, "description", "aliases", "aliasWeights", "relationships", "dimensions", "dimensionNames", "measures", "capabilities", "fieldNaming", "minimumAliasWeight", "event");
            foreach (var relation in semantic?["relationships"] as JsonArray ?? []) Check(relation as JsonObject, "models[].semantic.relationships[]", errors, "name", "target", "cardinality", "sourceProperty", "targetProperty", "description", "aliases", "aliasWeights");
            foreach (var operation in item?["operations"] as JsonArray ?? [])
                Check(operation as JsonObject, "models[].operations[]", errors, "id", "type", "inputContract", "outputContract", "requiredClaims");
            var security = item?["security"] as JsonObject;
            Check(security, "models[].security", errors, "operations");
            if (security?["operations"] is JsonObject securedOperations)
                foreach (var securedOperation in securedOperations) Check(securedOperation.Value as JsonObject, $"models[].security.operations.{securedOperation.Key}", errors, "requiredClaims", "policyRef", "tenantRequired");
        }
        foreach (var item in root["integrations"] as JsonArray ?? [])
        {
            var integration = item as JsonObject;
            Check(integration, "integrations[]", errors, "id", "kind", "model", "db", "api", "workflow", "operations", "hooks");
            var dbNode = integration?["db"] as JsonObject;
            Check(dbNode, "integrations[].db", errors, "connectionRef", "schema", "table", "key", "propertyMappings",
                "keyType", "valueGeneration", "columns", "indexes", "foreignKeys", "checks", "identity", "concurrency");
            Check(dbNode?["identity"] as JsonObject, "integrations[].db.identity", errors, "strategy", "scope");
            Check(dbNode?["concurrency"] as JsonObject, "integrations[].db.concurrency", errors, "property", "column");
            Check(dbNode?["keyType"] as JsonObject, "integrations[].db.keyType", errors, "name", "underlying");
            if (dbNode?["columns"] is JsonObject storageColumns)
                foreach (var column in storageColumns)
                    Check(column.Value as JsonObject, $"integrations[].db.columns.{column.Key}", errors, "maxLength", "precision", "scale", "required", "columnType", "name", "valueGeneration");
            foreach (var index in dbNode?["indexes"] as JsonArray ?? []) Check(index as JsonObject, "integrations[].db.indexes[]", errors, "name", "properties", "unique");
            foreach (var foreignKey in dbNode?["foreignKeys"] as JsonArray ?? []) Check(foreignKey as JsonObject, "integrations[].db.foreignKeys[]", errors, "name", "properties", "references", "onDelete");
            foreach (var check in dbNode?["checks"] as JsonArray ?? []) Check(check as JsonObject, "integrations[].db.checks[]", errors, "name", "sql");
            Check(integration?["api"] as JsonObject, "integrations[].api", errors, "domainRef", "endpointRefs", "baseUrlRef", "authenticationRef");
            Check(integration?["workflow"] as JsonObject, "integrations[].workflow", errors, "workflowRef", "taskQueue");
            var workflowKind = String(integration?["kind"]) == "workflow";
            if (integration?["operations"] is JsonObject policies)
                foreach (var (operationId, policyNode) in policies)
                {
                    var policyPath = $"integrations[].operations.{operationId}";
                    if (workflowKind) Check(policyNode as JsonObject, policyPath, errors, "workflowType", "input", "result", "signals", "timeout", "retry");
                    else
                    {
                        Check(policyNode as JsonObject, policyPath, errors, "endpointRef", "hookRefs", "timeout", "retry", "idempotencyKey", "pagination");
                        Check(policyNode?["pagination"] as JsonObject, policyPath + ".pagination", errors, "kind", "pageSize", "maxPages", "cursorParameter", "nextCursorPath");
                    }
                    Check(policyNode?["retry"] as JsonObject, policyPath + ".retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
                }
            foreach (var hook in integration?["hooks"] as JsonArray ?? [])
            {
                Check(hook as JsonObject, "integrations[].hooks[]", errors, "id", "type", "endpointRef", "serviceRef", "workflowRef", "inputContract", "outputContract", "timeout", "retry");
                Check(hook?["retry"] as JsonObject, "integrations[].hooks[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
            }
        }
        foreach (var service in (root["services"] as JsonArray ?? []).OfType<JsonObject>())
        {
            if (service.ContainsKey("kind"))
            {
                Check(service, "services[]", errors, "id", "kind", "contract", "contractVersion", "inputContract", "outputContract", "capabilities");
                continue;
            }
            Check(service, "services[]", errors, FoundgineYamlPlatformValidator.PlatformServiceFields);
            var persistence = service["persistence"] as JsonObject;
            Check(persistence, "services[].persistence", errors, "asset", "dbContext", "inbox");
            Check(persistence?["inbox"] as JsonObject, "services[].persistence.inbox", errors, "table");
            Check(service["events"] as JsonObject, "services[].events", errors, "topic", "publishing");
            foreach (var subscription in service["subscriptions"] as JsonArray ?? [])
                Check(subscription as JsonObject, "services[].subscriptions[]", errors, "model", "from", "consumerGroup");
            var composition = service["composition"] as JsonObject;
            Check(composition, "services[].composition", errors, "model", "initialLoad", "incremental", "deletionPropagation", "reconciliation", "parts", "completeness");
            Check(composition?["completeness"] as JsonObject, "services[].composition.completeness", errors, "timeout", "onTimeout");
            Check(composition?["reconciliation"] as JsonObject, "services[].composition.reconciliation", errors, "enabled", "interval");
            foreach (var part in composition?["parts"] as JsonArray ?? [])
            {
                Check(part as JsonObject, "services[].composition.parts[]", errors, "model", "required", "joinProperty", "via");
                Check((part as JsonObject)?["via"] as JsonObject, "services[].composition.parts[].via", errors, "part", "property");
            }
            Check(service["cache"] as JsonObject, "services[].cache", errors, "provider", "strategy", "key");
        }
        foreach (var auth in root["authentication"] as JsonArray ?? []) Check(auth as JsonObject, "authentication[]", errors, "id", "type", "credentialRef", "scopes", "providerRef");
        foreach (var workflow in root["workflows"] as JsonArray ?? []) Check(workflow as JsonObject, "workflows[]", errors, "id", "engine", "workflowType", "inputContract", "outputContract", "activityServiceRefs");
        foreach (var mapping in root["mappings"] as JsonArray ?? []) Check(mapping as JsonObject, "mappings[]", errors, "id", "kind", "source", "target", "transformRef", "required");
        if (root["extensions"] is JsonObject extensions)
            foreach (var extension in extensions) if (extension.Value is JsonObject ext && extension.Key == "foundgine.http")
            {
                Check(ext, "extensions.foundgine.http", errors, "domains");
                foreach (var domain in ext["domains"] as JsonArray ?? [])
                {
                    Check(domain as JsonObject, "extensions.foundgine.http.domains[]", errors, "id", "baseUrlRef", "authenticationRef", "endpoints");
                    foreach (var endpoint in domain?["endpoints"] as JsonArray ?? [])
                    {
                        Check(endpoint as JsonObject, "extensions.foundgine.http.endpoints[]", errors, "id", "method", "path", "query", "headers", "requestContract", "responseContract", "pagination", "timeout", "retry", "idempotencyKey");
                        Check(endpoint?["pagination"] as JsonObject, "extensions.foundgine.http.endpoints[].pagination", errors, "kind", "pageSize", "maxPages", "cursorParameter", "nextCursorPath");
                        Check(endpoint?["retry"] as JsonObject, "extensions.foundgine.http.endpoints[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
                    }
                }
            }
    }

    private static void Check(JsonObject? obj, string path, List<string> errors, params string[] allowed)
    {
        if (obj is null) return;
        var set = allowed.ToHashSet(StringComparer.Ordinal);
        foreach (var key in obj.Select(pair => pair.Key))
            if (!set.Contains(key)) errors.Add($"Unknown field '{path}.{key}'.");
    }

    private static HashSet<string> Index(JsonArray? items, string kind, List<string> errors)
    {
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in items?.OfType<JsonObject>() ?? [])
        {
            var id = String(item["id"]);
            if (id is null) errors.Add($"Each {kind} declaration requires an id.");
            else if (!ids.Add(id)) errors.Add($"Duplicate {kind} id '{id}'.");
        }
        return ids;
    }

    private static void ValidateNoInlineSecrets(JsonNode? node, string path, List<string> errors)
    {
        if (node is JsonObject obj)
            foreach (var pair in obj)
            {
                if (SecretPropertyNames.Contains(pair.Key)) errors.Add($"Inline secret-bearing property '{path}.{pair.Key}' is forbidden; use a host-owned reference.");
                ValidateNoInlineSecrets(pair.Value, $"{path}.{pair.Key}", errors);
            }
        else if (node is JsonArray array)
            for (var i = 0; i < array.Count; i++) ValidateNoInlineSecrets(array[i], $"{path}[{i}]", errors);
    }

    private static readonly HashSet<string> KeyUnderlyingTypes = new(StringComparer.Ordinal) { "int32", "int64", "string", "uuid" };
    private static readonly HashSet<string> DeleteBehaviors = new(StringComparer.Ordinal) { "restrict", "cascade", "setNull", "noAction" };

    // Storage facts consumed by the EF Core / JPA scaffolding generators. All optional; shape-checked here,
    // property names are checked by the generators against the entity type.
    private static void ValidateDbStorage(JsonObject db, string label, IEnumerable<string> models, List<string> errors)
    {
        var path = $"Integration '{label}' db";
        if (db["keyType"] is JsonNode keyTypeNode)
        {
            if (keyTypeNode is not JsonObject keyType || String(keyType["name"]) is not { Length: > 0 })
                errors.Add($"{path}.keyType requires a name.");
            else if (String(keyType["underlying"]) is not { } underlying || !KeyUnderlyingTypes.Contains(underlying))
                errors.Add($"{path}.keyType.underlying must be one of int32, int64, string, uuid.");
        }
        if (db["valueGeneration"] is JsonNode generation && String(generation) is not ("identity" or "none"))
            errors.Add($"{path}.valueGeneration must be 'identity' or 'none'.");
        if (db["columns"] is JsonNode columnsNode)
        {
            if (columnsNode is not JsonObject columns) errors.Add($"{path}.columns must be a map of property name to column facets.");
            else foreach (var (property, facetsNode) in columns)
            {
                if (facetsNode is not JsonObject facets) { errors.Add($"{path}.columns.{property} must be a map."); continue; }
                foreach (var facet in new[] { "maxLength", "precision", "scale" })
                    if (facets[facet] is JsonNode n && (n is not JsonValue v || !v.TryGetValue<int>(out var number) || number < (facet == "scale" ? 0 : 1)))
                        errors.Add($"{path}.columns.{property}.{facet} must be a {(facet == "scale" ? "non-negative" : "positive")} integer.");
                if (facets["scale"] is not null && facets["precision"] is null) errors.Add($"{path}.columns.{property}.scale requires precision.");
                if (facets["required"] is JsonNode r && (r is not JsonValue rv || !rv.TryGetValue<bool>(out _)))
                    errors.Add($"{path}.columns.{property}.required must be a boolean.");
            }
        }
        var names = new HashSet<string>(StringComparer.Ordinal);
        void UniqueName(JsonObject item, string kind)
        {
            if (String(item["name"]) is { } name && !names.Add(name)) errors.Add($"{path} declares {kind} name '{name}' more than once.");
        }
        static bool HasProperties(JsonObject item) =>
            item["properties"] is JsonArray props && props.Count > 0 && props.All(x => String(x) is { Length: > 0 });
        foreach (var index in (db["indexes"] as JsonArray ?? []).OfType<JsonObject>())
        {
            if (!HasProperties(index)) errors.Add($"{path} index requires a non-empty properties list.");
            if (index["unique"] is JsonNode u && (u is not JsonValue uv || !uv.TryGetValue<bool>(out _))) errors.Add($"{path} index unique must be a boolean.");
            UniqueName(index, "index");
        }
        var known = models.ToHashSet(StringComparer.Ordinal);
        foreach (var foreignKey in (db["foreignKeys"] as JsonArray ?? []).OfType<JsonObject>())
        {
            if (!HasProperties(foreignKey)) errors.Add($"{path} foreign key requires a non-empty properties list.");
            var reference = String(foreignKey["references"]);
            if (reference is null || !ModelReference.IsMatch(reference)) errors.Add($"{path} foreign key references must be a 'Name@version' reference.");
            else if (!known.Contains(reference)) errors.Add($"{path} foreign key references unknown model '{reference}'.");
            if (foreignKey["onDelete"] is JsonNode d && (String(d) is not { } behavior || !DeleteBehaviors.Contains(behavior)))
                errors.Add($"{path} foreign key onDelete must be one of restrict, cascade, setNull, noAction.");
            UniqueName(foreignKey, "foreign key");
        }
        foreach (var check in (db["checks"] as JsonArray ?? []).OfType<JsonObject>())
        {
            if (String(check["name"]) is not { Length: > 0 } || String(check["sql"]) is not { Length: > 0 }) errors.Add($"{path} check requires name and sql.");
            UniqueName(check, "check");
        }
    }

    private static void RequireString(JsonObject obj, string key, string path, List<string> errors)
    {
        if (String(obj[key]) is null) errors.Add($"{path}.{key} is required and must be a non-empty string.");
    }

    private static string? String(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text) ? text : null;
    private static int? Int(JsonNode? node) => node is JsonValue value && value.TryGetValue<int>(out var number) ? number : null;


    private static JsonObject Normalize(JsonObject source)
    {
        var document = (JsonObject)source.DeepClone();
        foreach (var model in document["models"] as JsonArray ?? [])
        {
            if (model is not JsonObject modelObject) continue;
            if (modelObject["contractVersion"] is null && String(modelObject["version"]) is { } version)
                modelObject["contractVersion"] = version;
            foreach (var property in modelObject["properties"] as JsonArray ?? [])
                if (property is JsonObject propertyObject && propertyObject["nullable"] is null)
                    propertyObject["nullable"] = false;
        }
        return document;
    }

    private static string Canonicalize(JsonNode node)
    {
        var canonical = Sort(node);
        return canonical.ToJsonString(new JsonSerializerOptions
        {
            WriteIndented = false,
            Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
        });
    }

    private static JsonNode Sort(JsonNode node) => node switch
    {
        JsonObject obj => new JsonObject(obj.OrderBy(pair => pair.Key, StringComparer.Ordinal)
            .Select(pair => KeyValuePair.Create(pair.Key, pair.Value is null ? null : Sort(pair.Value))).ToArray()),
        JsonArray array => new JsonArray(array.Select(item => item is null ? null : Sort(item)).ToArray()),
        _ => node.DeepClone()
    };
}

public sealed class FoundgineYamlConfigurationException(IReadOnlyList<string> errors)
    : InvalidOperationException("Foundgine YAML configuration is invalid:\n - " + string.Join("\n - ", errors))
{
    public IReadOnlyList<string> Errors { get; } = errors;
}
