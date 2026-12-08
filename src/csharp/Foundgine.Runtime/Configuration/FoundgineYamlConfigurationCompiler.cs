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
        return new FoundgineYamlCompilation(normalized, canonical, fingerprint);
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

            var integration = chosen["integration"] as JsonObject ?? new JsonObject();
            var db = integration["db"] as JsonObject;
            var api = integration["api"] as JsonObject;
            selected.Add(new FoundgineYamlModelBinding(
                String(chosen["name"])!, String(chosen["version"])!, String(chosen["classification"])!,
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

        var services = (root["services"] as JsonArray ?? []).OfType<JsonObject>().Select(x =>
            new FoundgineYamlServiceRequirement(String(x["id"])!, String(x["kind"])!, String(x["contract"])!, String(x["contractVersion"])!)).ToArray();
        var authentication = (root["authentication"] as JsonArray ?? []).OfType<JsonObject>().Select(x =>
            new FoundgineYamlAuthenticationRequirement(String(x["id"])!, String(x["type"])!, String(x["credentialRef"])!)).ToArray();
        var httpDomains = root["extensions"]?["foundgine.http"]?["domains"] as JsonArray ?? new JsonArray();
        var endpoints = httpDomains.OfType<JsonObject>().SelectMany(domain =>
            (domain["endpoints"] as JsonArray ?? []).OfType<JsonObject>().Select(endpoint =>
                new FoundgineYamlEndpointRequirement(String(domain["id"])!, String(endpoint["id"])!, String(endpoint["method"])!, String(endpoint["path"])!))).ToArray();

        var hooks = modelNodes.OfType<JsonObject>().SelectMany(model =>
            (model["hooks"] as JsonArray ?? []).OfType<JsonObject>().Select(hook =>
                new FoundgineYamlHookRequirement(String(model["name"])!, String(model["version"])!, String(hook["id"])!,
                    String(hook["type"])!, String(hook["serviceRef"]), String(hook["endpointRef"]), String(hook["workflowRef"]))))
            .Where(h => selected.Any(m => m.Name == h.ModelName && m.Version == h.ModelVersion)).ToArray();

        return new FoundgineYamlActivationPlan(String(root["domain"]?["name"])!, String(root["domain"]?["version"])!,
            compilation.Fingerprint, selected.OrderBy(x => x.Name, StringComparer.Ordinal).ToArray(), services, authentication, endpoints, hooks);
    }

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
        foreach (var model in models?.OfType<JsonObject>() ?? [])
        {
            var name = String(model["name"]);
            var version = String(model["version"]);
            var classification = String(model["classification"]);
            if (name is null) { errors.Add("Each model requires a name."); continue; }
            if (version is null) errors.Add($"Model '{name}' requires a version.");
            if (classification is not ("db" or "api")) errors.Add($"Model '{name}' must declare classification 'db' or 'api'.");
            var identity = $"{name}@{version}";
            if (!identities.Add(identity)) errors.Add($"Duplicate model identity '{identity}'.");
            modelNames.Add(name);

            var integration = model["integration"] as JsonObject;
            var hasDb = integration?["db"] is JsonObject;
            var hasApi = integration?["api"] is JsonObject;
            if (hasDb == hasApi || (classification == "db" && !hasDb) || (classification == "api" && !hasApi))
                errors.Add($"Model '{name}' must declare exactly one source binding matching classification '{classification}'.");

            var properties = new HashSet<string>(StringComparer.Ordinal);
            foreach (var property in (model["properties"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var propertyName = String(property["name"]);
                if (propertyName is null) errors.Add($"Model '{name}' contains a property without a name.");
                else if (!properties.Add(propertyName)) errors.Add($"Model '{name}' contains duplicate property '{propertyName}'.");
            }

            if (hasDb)
            {
                var db = (JsonObject)integration!["db"]!;
                RequireString(db, "connectionRef", $"model '{name}'.integration.db", errors);
                RequireString(db, "table", $"model '{name}'.integration.db", errors);
            }
            if (hasApi)
            {
                var api = (JsonObject)integration!["api"]!;
                RequireString(api, "domainRef", $"model '{name}'.integration.api", errors);
                var apiDomainRef = String(api["domainRef"]);
                if (apiDomainRef is not null && !extensionDomainIds.Contains(apiDomainRef)) errors.Add($"Model '{name}' references unknown HTTP domain '{apiDomainRef}'.");
                if (api["endpointRefs"] is not JsonArray refs || refs.Count == 0)
                    errors.Add($"Model '{name}' API source requires endpointRefs.");
                else foreach (var endpointRef in refs.Select(String).Where(x => x is not null))
                {
                    if (!extensionEndpoints.Contains(endpointRef!)) errors.Add($"Model '{name}' references unknown HTTP endpoint '{endpointRef}'.");
                    else if (apiDomainRef is not null && endpointDomains.TryGetValue(endpointRef!, out var endpointDomain) && endpointDomain != apiDomainRef)
                        errors.Add($"Model '{name}' endpoint '{endpointRef}' belongs to HTTP domain '{endpointDomain}', not '{apiDomainRef}'.");
                }
                var authRef = String(api["authenticationRef"]);
                if (authRef is not null && !authentication.Contains(authRef)) errors.Add($"Model '{name}' references unknown authentication '{authRef}'.");
            }

            var modelHookIds = (model["hooks"] as JsonArray ?? []).OfType<JsonObject>().Select(h => String(h["id"])).Where(id => id is not null).ToHashSet(StringComparer.Ordinal);
            foreach (var operation in (model["operations"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var endpointRef = String(operation["endpointRef"]);
                if (endpointRef is not null && !extensionEndpoints.Contains(endpointRef)) errors.Add($"Operation '{String(operation["id"])}' references unknown endpoint '{endpointRef}'.");
                else if (endpointRef is not null && hasApi && String(integration?["api"]?["domainRef"]) is { } operationDomain
                    && endpointDomains.TryGetValue(endpointRef, out var operationEndpointDomain) && operationEndpointDomain != operationDomain)
                    errors.Add($"Operation '{String(operation["id"])}' endpoint '{endpointRef}' belongs to HTTP domain '{operationEndpointDomain}', not '{operationDomain}'.");
                foreach (var hookRef in (operation["hookRefs"] as JsonArray ?? []).Select(String).Where(id => id is not null))
                    if (!modelHookIds.Contains(hookRef)) errors.Add($"Operation '{String(operation["id"])}' references unknown hook '{hookRef}'.");
                foreach (var claim in (operation["requiredClaims"] as JsonArray ?? []))
                    if (String(claim) is null) errors.Add($"Operation '{String(operation["id"])}' has an invalid required claim.");
            }
            foreach (var hook in (model["hooks"] as JsonArray ?? []).OfType<JsonObject>())
            {
                var hookType = String(hook["type"]);
                var hasService = String(hook["serviceRef"]) is { } serviceRef && services.Contains(serviceRef);
                var hasEndpoint = String(hook["endpointRef"]) is { } hookEndpoint && extensionEndpoints.Contains(hookEndpoint);
                if (hookType == "custom" && !hasService) errors.Add($"Custom hook '{String(hook["id"])}' must reference a registered service.");
                if (hookType == "api" && !hasEndpoint) errors.Add($"API hook '{String(hook["id"])}' must reference a declared endpoint.");
                var workflowRef = String(hook["workflowRef"]);
                if (hookType == "workflow" && (workflowRef is null || !workflows.Contains(workflowRef))) errors.Add($"Workflow hook '{String(hook["id"])}' must reference a declared workflow.");
            }
        }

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
        ValidateMappings(root["mappings"] as JsonArray, root["services"] as JsonArray, errors);
        ValidateWorkflowServices(root["workflows"] as JsonArray, services, errors);
        ValidateCredentialReferences(root["authentication"] as JsonArray, errors);
        ValidateNoInlineSecrets(root, "$", errors);
        return errors;
    }



    /// <summary>
    /// Database assets are optional. Once any is declared, every models[].integration.db.connectionRef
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
        foreach (var model in (root["models"] as JsonArray ?? []).OfType<JsonObject>())
        {
            var reference = String((model["integration"] as JsonObject)?["db"]?["connectionRef"]);
            if (reference is not null && !ids.Contains(reference))
                errors.Add($"Model '{String(model["name"])}' references unknown asset '{reference}'.");
        }
    }

    private static void ValidateRequiredStructure(JsonObject root, List<string> errors)
    {
        var scalarTypes = new HashSet<string>(StringComparer.Ordinal)
        { "string", "boolean", "int32", "int64", "decimal", "float32", "float64", "uuid", "date", "time", "datetime", "binary", "object", "array" };
        foreach (var model in root["models"] as JsonArray ?? [])
        {
            if (model is not JsonObject obj) { errors.Add("Each models entry must be an object."); continue; }
            foreach (var required in new[] { "name", "classification", "version" }) RequireString(obj, required, "models[]", errors);
            if (obj["properties"] is not JsonArray properties) errors.Add($"Model '{String(obj["name"])}' requires a properties array.");
            else foreach (var property in properties.OfType<JsonObject>())
            {
                RequireString(property, "name", "models[].properties[]", errors);
                if (property.ContainsKey("semantic") && (property["semantic"] is not JsonValue semanticFlag || !semanticFlag.TryGetValue<bool>(out _)))
                    errors.Add($"Property '{String(property["name"])}' on model '{String(obj["name"])}' semantic must be a boolean.");
                var type = String(property["type"]);
                if (type is null || !scalarTypes.Contains(type)) errors.Add($"Property '{String(property["name"])}' has an unsupported or missing scalar type '{type}'.");
            }
            if (obj["integration"] is not JsonObject) errors.Add($"Model '{String(obj["name"])}' requires an integration object.");
            foreach (var operation in obj["operations"] as JsonArray ?? [])
            {
                if (operation is JsonObject op) { RequireString(op, "id", "models[].operations[]", errors); RequireString(op, "type", "models[].operations[]", errors); }
            }
            foreach (var hook in obj["hooks"] as JsonArray ?? [])
            {
                if (hook is JsonObject hookObject) { RequireString(hookObject, "id", "models[].hooks[]", errors); RequireString(hookObject, "type", "models[].hooks[]", errors); }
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
        foreach (var service in root["services"] as JsonArray ?? [])
            if (service is JsonObject obj) foreach (var field in new[] { "id", "kind", "contract", "contractVersion" }) RequireString(obj, field, "services[]", errors);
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

    private static void ValidateUnknownFields(JsonObject root, List<string> errors)
    {
        Check(root, "$", errors, "schemaVersion", "domain", "models", "services", "authentication", "workflows", "mappings", "extensions", "assets");
        foreach (var asset in root["assets"] as JsonArray ?? [])
            Check(asset as JsonObject, "assets[]", errors, "id", "kind", "connectionStringRef");
        Check(root["domain"] as JsonObject, "domain", errors, "name", "namespace", "version", "description");
        foreach (var item in root["models"] as JsonArray ?? [])
        {
            Check(item as JsonObject, "models[]", errors, "name", "classification", "version", "contractVersion", "description", "properties", "semantic", "integration", "operations", "hooks", "security");
            foreach (var property in item?["properties"] as JsonArray ?? []) Check(property as JsonObject, "models[].properties[]", errors, "name", "type", "nullable", "description", "format", "itemType", "default", "classification", "semantic");
            var semantic = item?["semantic"] as JsonObject;
            Check(semantic, "models[].semantic", errors, "description", "aliases", "aliasWeights", "relationships", "dimensions", "measures", "capabilities");
            foreach (var relation in semantic?["relationships"] as JsonArray ?? []) Check(relation as JsonObject, "models[].semantic.relationships[]", errors, "name", "target", "cardinality", "sourceProperty", "targetProperty", "description", "aliases", "aliasWeights");
            var integration = item?["integration"] as JsonObject;
            Check(integration, "models[].integration", errors, "db", "api");
            Check(integration?["db"] as JsonObject, "models[].integration.db", errors, "connectionRef", "schema", "table", "key", "propertyMappings");
            Check(integration?["api"] as JsonObject, "models[].integration.api", errors, "domainRef", "endpointRefs", "baseUrlRef", "authenticationRef");
            foreach (var operation in item?["operations"] as JsonArray ?? [])
            {
                Check(operation as JsonObject, "models[].operations[]", errors, "id", "type", "inputContract", "outputContract", "endpointRef", "hookRefs", "requiredClaims", "timeout", "retry", "idempotencyKey", "pagination");
                Check(operation?["retry"] as JsonObject, "models[].operations[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
                Check(operation?["pagination"] as JsonObject, "models[].operations[].pagination", errors, "kind", "pageSize", "maxPages", "cursorParameter", "nextCursorPath");
            }
            foreach (var hook in item?["hooks"] as JsonArray ?? [])
            {
                Check(hook as JsonObject, "models[].hooks[]", errors, "id", "type", "endpointRef", "serviceRef", "workflowRef", "inputContract", "outputContract", "timeout", "retry");
                Check(hook?["retry"] as JsonObject, "models[].hooks[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
            }
            var security = item?["security"] as JsonObject;
            Check(security, "models[].security", errors, "operations");
            if (security?["operations"] is JsonObject securedOperations)
                foreach (var securedOperation in securedOperations) Check(securedOperation.Value as JsonObject, $"models[].security.operations.{securedOperation.Key}", errors, "requiredClaims", "policyRef", "tenantRequired");
        }
        foreach (var service in root["services"] as JsonArray ?? []) Check(service as JsonObject, "services[]", errors, "id", "kind", "contract", "contractVersion", "inputContract", "outputContract", "capabilities");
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
