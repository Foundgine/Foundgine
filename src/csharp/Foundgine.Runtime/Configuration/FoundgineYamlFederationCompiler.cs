using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json.Nodes;

namespace Foundgine.Runtime.Configuration;

/// <summary>Compiles the provider-neutral federation declarations in extensions.foundgine.federation.</summary>
public static class FoundgineYamlFederationCompiler
{
    /// <summary>Combines federation ownership with the existing integration compiler's resolved source and operation bindings.</summary>
    public static FoundgineYamlFederationExecutionPlan CompileExecutionPlan(
        FoundgineYamlCompilation compilation,
        IReadOnlyDictionary<string, string>? selectedVersions = null)
    {
        var federation = Compile(compilation);
        var activation = FoundgineYamlConfigurationCompiler.CreateActivationPlan(compilation, selectedVersions);
        var integrations = FoundgineYamlIntegrationCompiler.Compile(compilation, selectedVersions);
        var owners = federation.Domains.SelectMany(domain => domain.Models.Select(model =>
            (Key: Key(model.Name, model.Version), Domain: domain.Id))).ToDictionary(x => x.Key, x => x.Domain, StringComparer.OrdinalIgnoreCase);
        var bindings = activation.Models.Select(model =>
        {
            if (!owners.ContainsKey(Key(model.Name, model.Version)))
                throw new FoundgineYamlConfigurationException([$"Activated model '{model.Name}@{model.Version}' has no federation owner."]);
            return new FoundgineYamlFederatedModelExecutionBinding(model.Name, model.Version, model.Classification);
        }).ToArray();
        var domains = federation.Domains.Select(domain => new FoundgineYamlFederatedDomainExecutionBinding(
            domain.Id, Array.AsReadOnly(bindings.Where(binding => string.Equals(owners[Key(binding.Name, binding.Version)], domain.Id, StringComparison.OrdinalIgnoreCase)).ToArray())))
            .ToArray();
        return new FoundgineYamlFederationExecutionPlan(compilation.Fingerprint, federation, Array.AsReadOnly(domains), integrations);
    }

    public static FoundgineYamlFederationPlan Compile(FoundgineYamlCompilation compilation)
    {
        ArgumentNullException.ThrowIfNull(compilation);
        var root = compilation.Document;
        var declaration = root["extensions"]?["foundgine.federation"] as JsonObject
            ?? throw new FoundgineYamlConfigurationException(["extensions.foundgine.federation is required to compile a federation plan."]);
        var errors = new List<string>();
        CheckFields(declaration, "extensions.foundgine.federation", errors, "domains", "identities", "relationships", "workflows", "entries");
        if (declaration["domains"] is not JsonArray) errors.Add("Federation domains must be a list.");
        if (declaration["identities"] is not JsonArray) errors.Add("Federation identities must be a list.");
        if (declaration["relationships"] is not JsonArray) errors.Add("Federation relationships must be a list.");
        if (declaration["workflows"] is not null && declaration["workflows"] is not JsonArray) errors.Add("Federation workflows must be a list.");
        var models = (root["models"] as JsonArray ?? []).OfType<JsonObject>().ToArray();
        var modelIndex = models.ToDictionary(x => Key(Text(x["name"]), Text(x["version"])), StringComparer.OrdinalIgnoreCase);

        var domains = new List<FoundgineYamlFederationDomain>();
        var domainIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var owners = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var node in declaration["domains"] as JsonArray ?? [])
        {
            if (node is not JsonObject domain) { errors.Add("Federation domains entries must be objects."); continue; }
            CheckFields(domain, "federation.domains[]", errors, "id", "models");
            var id = Text(domain["id"]);
            if (id is null) { errors.Add("Federation domain id is required."); continue; }
            if (!domainIds.Add(id)) errors.Add($"Duplicate federation domain '{id}'.");
            var references = new List<FoundgineYamlModelReference>();
            foreach (var modelNode in domain["models"] as JsonArray ?? [])
            {
                if (modelNode is not JsonObject modelRef) { errors.Add($"Federation domain '{id}' models entries must be objects."); continue; }
                CheckFields(modelRef, "federation.domains[].models[]", errors, "name", "version");
                var name = Text(modelRef["name"]); var version = Text(modelRef["version"]);
                if (name is null || version is null) { errors.Add($"Federation domain '{id}' model references require name and version."); continue; }
                var key = Key(name, version);
                if (!modelIndex.ContainsKey(key)) errors.Add($"Federation domain '{id}' references unknown model '{key}'.");
                if (owners.TryGetValue(key, out var previous)) errors.Add($"Model '{key}' is owned by both '{previous}' and '{id}'.");
                else owners[key] = id;
                references.Add(new(name, version));
            }
            if (references.Count == 0) errors.Add($"Federation domain '{id}' must own at least one model version.");
            domains.Add(new(id, references.AsReadOnly()));
        }
        foreach (var modelKey in modelIndex.Keys)
            if (!owners.ContainsKey(modelKey)) errors.Add($"Model '{modelKey}' has no federation domain owner.");

        var identities = new List<FoundgineYamlFederatedIdentity>();
        var identityNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var node in declaration["identities"] as JsonArray ?? [])
        {
            if (node is not JsonObject identity) { errors.Add("Federation identities entries must be objects."); continue; }
            CheckFields(identity, "federation.identities[]", errors, "name", "canonical", "owner", "anchors");
            var name = Text(identity["name"]); var canonical = Text(identity["canonical"]); var owner = Text(identity["owner"]);
            if (name is null || canonical is null || owner is null) { errors.Add("Federated identities require name, canonical and owner."); continue; }
            if (!identityNames.Add(name)) errors.Add($"Duplicate federated identity '{name}'.");
            if (!domainIds.Contains(owner)) errors.Add($"Federated identity '{name}' references unknown owner domain '{owner}'.");
            var anchors = new List<FoundgineYamlIdentityAnchor>();
            foreach (var anchorNode in identity["anchors"] as JsonArray ?? [])
            {
                if (anchorNode is not JsonObject anchor) { errors.Add($"Identity '{name}' anchors must be objects."); continue; }
                CheckFields(anchor, "federation.identities[].anchors[]", errors, "domain", "model", "version", "property");
                var domain = Text(anchor["domain"]); var model = Text(anchor["model"]); var version = Text(anchor["version"]); var property = Text(anchor["property"]);
                if (domain is null || model is null || version is null || property is null) { errors.Add($"Identity '{name}' anchors require domain, model, version and property."); continue; }
                var modelKey = Key(model, version);
                if (!domainIds.Contains(domain)) errors.Add($"Identity '{name}' anchor references unknown domain '{domain}'.");
                if (!owners.TryGetValue(modelKey, out var actualOwner) || !string.Equals(actualOwner, domain, StringComparison.OrdinalIgnoreCase))
                    errors.Add($"Identity '{name}' anchor '{domain}/{modelKey}' does not match declared model ownership.");
                if (modelIndex.TryGetValue(modelKey, out var modelNode) && !(modelNode["properties"] as JsonArray ?? []).OfType<JsonObject>().Any(p => string.Equals(Text(p["name"]), property, StringComparison.OrdinalIgnoreCase)))
                    errors.Add($"Identity '{name}' anchor references unknown property '{modelKey}.{property}'.");
                anchors.Add(new(domain, model, version, property));
            }
            if (!anchors.Any(x => string.Equals(x.Domain, owner, StringComparison.OrdinalIgnoreCase))) errors.Add($"Identity '{name}' must have an anchor in its owner domain '{owner}'.");
            if (anchors.Select(x => x.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() < 2) errors.Add($"Identity '{name}' must connect at least two domains.");
            identities.Add(new(name, canonical, owner, anchors.AsReadOnly()));
        }

        var relationships = new List<FoundgineYamlFederatedRelationship>();
        var relationshipNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var node in declaration["relationships"] as JsonArray ?? [])
        {
            if (node is not JsonObject relation) { errors.Add("Federation relationships entries must be objects."); continue; }
            CheckFields(relation, "federation.relationships[]", errors, "name", "identity", "target", "cardinality", "description");
            var name = Text(relation["name"]); var identity = Text(relation["identity"]); var target = relation["target"] as JsonObject;
            if (target is not null) CheckFields(target, "federation.relationships[].target", errors, "domain", "model", "version");
            var domain = target is null ? null : Text(target["domain"]); var model = target is null ? null : Text(target["model"]);
            var version = target is null ? null : Text(target["version"]); var cardinality = Text(relation["cardinality"]);
            if (name is null || identity is null || domain is null || model is null || version is null || cardinality is null)
            { errors.Add("Federation relationships require name, identity, target.domain/model/version and cardinality."); continue; }
            if (!relationshipNames.Add(name)) errors.Add($"Duplicate federated relationship '{name}'.");
            if (!identityNames.Contains(identity)) errors.Add($"Relationship '{name}' references unknown identity '{identity}'.");
            if (!owners.TryGetValue(Key(model, version), out var actualOwner) || !string.Equals(actualOwner, domain, StringComparison.OrdinalIgnoreCase))
                errors.Add($"Relationship '{name}' target '{domain}/{Key(model, version)}' is not owned by that domain.");
            if (cardinality is not ("one" or "many")) errors.Add($"Relationship '{name}' cardinality must be 'one' or 'many'.");
            relationships.Add(new(name, identity, domain, model, version, cardinality));
        }

        var workflows = new List<FoundgineYamlFederatedWorkflow>();
        var workflowNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var node in declaration["workflows"] as JsonArray ?? [])
        {
            if (node is not JsonObject workflow) { errors.Add("Federation workflows entries must be objects."); continue; }
            CheckFields(workflow, "federation.workflows[]", errors, "name", "version", "intent", "subject", "domains", "execution", "output", "consistency");
            if (workflow["consistency"] is { } consistency)
            {
                var declared = (workflow["domains"] as JsonArray ?? []).Select(Text).ToHashSet(StringComparer.OrdinalIgnoreCase);
                if (consistency is not JsonObject levels) errors.Add("federation.workflows[].consistency must be a mapping.");
                else
                {
                    CheckFields(levels, "federation.workflows[].consistency", errors, "default", "domains");
                    if (levels["default"] is { } fallback && Text(fallback) is not ("cached" or "verified"))
                        errors.Add("Consistency must be 'cached' or 'verified'.");
                    foreach (var (domain, level) in levels["domains"] as JsonObject ?? [])
                    {
                        if (!declared.Contains(domain)) errors.Add($"Consistency names domain '{domain}', which the workflow does not use.");
                        if (Text(level) is not ("cached" or "verified")) errors.Add("Consistency must be 'cached' or 'verified'.");
                    }
                }
            }
            var workflowName = Text(workflow["name"]); var workflowVersion = Text(workflow["version"]);
            var intent = workflow["intent"] as JsonObject; var subject = workflow["subject"] as JsonObject;
            var execution = workflow["execution"] as JsonObject; var output = workflow["output"] as JsonObject;
            if (workflowName is null || workflowVersion is null || intent is null || subject is null || execution is null || output is null)
            { errors.Add("Federation workflows require name, version, intent, subject, execution and output mappings."); continue; }
            if (!workflowNames.Add(Key(workflowName, workflowVersion))) errors.Add($"Duplicate federation workflow '{workflowName}@{workflowVersion}'.");
            CheckFields(intent, "federation.workflows[].intent", errors, "name", "description");
            CheckFields(subject, "federation.workflows[].subject", errors, "identity", "domain", "capability");
            CheckFields(execution, "federation.workflows[].execution", errors, "mode", "combine", "maxSteps");
            CheckFields(output, "federation.workflows[].output", errors, "entity", "fields");
            var intentName = Text(intent["name"]); var intentDescription = Text(intent["description"]);
            var subjectIdentity = Text(subject["identity"]); var subjectDomain = Text(subject["domain"]); var capability = Text(subject["capability"]);
            var mode = Text(execution["mode"]); var combine = Text(execution["combine"]);
            var maxSteps = execution["maxSteps"] is JsonValue maxNode && maxNode.TryGetValue<int>(out var max) ? max : 0;
            var outputEntity = Text(output["entity"]);
            if (intentName is null || intentDescription is null || subjectIdentity is null || subjectDomain is null || capability is null
                || mode is null || combine is null || outputEntity is null || maxSteps is < 1 or > 64)
                errors.Add($"Federation workflow '{workflowName}' has missing or invalid intent, subject, execution or output values.");
            if (subjectIdentity is not null && !identityNames.Contains(subjectIdentity)) errors.Add($"Workflow '{workflowName}' references unknown identity '{subjectIdentity}'.");
            if (subjectDomain is not null && !domainIds.Contains(subjectDomain)) errors.Add($"Workflow '{workflowName}' references unknown subject domain '{subjectDomain}'.");
            var allowedDomains = (workflow["domains"] as JsonArray ?? []).Select(Text).Where(x => x is not null).Cast<string>().ToArray();
            if (allowedDomains.Length == 0) errors.Add($"Workflow '{workflowName}' must declare at least one participating domain.");
            foreach (var allowedDomain in allowedDomains)
                if (!domainIds.Contains(allowedDomain)) errors.Add($"Workflow '{workflowName}' references unknown domain '{allowedDomain}'.");
            if (subjectDomain is not null && !allowedDomains.Contains(subjectDomain, StringComparer.OrdinalIgnoreCase))
                errors.Add($"Workflow '{workflowName}' subject domain '{subjectDomain}' must be in its participating domains.");
            if (subjectIdentity is not null && subjectDomain is not null)
            {
                var identityOwner = identities.FirstOrDefault(x => string.Equals(x.Name, subjectIdentity, StringComparison.OrdinalIgnoreCase))?.Owner;
                if (identityOwner is not null && !string.Equals(identityOwner, subjectDomain, StringComparison.OrdinalIgnoreCase))
                    errors.Add($"Workflow '{workflowName}' subject domain must own identity '{subjectIdentity}'.");
            }
            if (mode is not ("derived" or "explicit")) errors.Add($"Workflow '{workflowName}' execution.mode must be 'derived' or 'explicit'.");
            if (combine is not ("intersect" or "union" or "merge")) errors.Add($"Workflow '{workflowName}' execution.combine must be intersect, union or merge.");
            var outputFields = new List<FoundgineYamlFederatedOutputField>();
            foreach (var fieldNode in output["fields"] as JsonArray ?? [])
            {
                if (fieldNode is not JsonObject field) { errors.Add($"Workflow '{workflowName}' output fields must be objects."); continue; }
                CheckFields(field, "federation.workflows[].output.fields[]", errors, "name", "from");
                var fieldName = Text(field["name"]); var from = Text(field["from"]);
                if (fieldName is null || from is null) errors.Add($"Workflow '{workflowName}' output fields require name and from.");
                else outputFields.Add(new(fieldName, from));
            }
            if (outputFields.Count == 0) errors.Add($"Workflow '{workflowName}' must declare at least one output field.");
            if (intentName is not null && intentDescription is not null && subjectIdentity is not null && subjectDomain is not null
                && capability is not null && mode is not null && combine is not null && outputEntity is not null && maxSteps is >= 1 and <= 64)
            {
                var subjectAnchors = identities.FirstOrDefault(x => string.Equals(x.Name, subjectIdentity, StringComparison.OrdinalIgnoreCase))?.Anchors.Select(anchor => new FoundgineYamlFederatedIdentityAnchor(anchor.Domain, anchor.Model, anchor.Version, anchor.Property))
                    .ToArray() ?? Array.Empty<FoundgineYamlFederatedIdentityAnchor>();
                if (subjectAnchors.Length != allowedDomains.Length ||
                    subjectAnchors.Select(anchor => anchor.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() != subjectAnchors.Length ||
                    allowedDomains.Any(domain => !subjectAnchors.Any(anchor => string.Equals(anchor.Domain, domain, StringComparison.OrdinalIgnoreCase))))
                    errors.Add($"Workflow '{workflowName}' must declare exactly one shared-identity anchor for every participating domain.");
                if (allowedDomains.Distinct(StringComparer.OrdinalIgnoreCase).Count() != allowedDomains.Length)
                    errors.Add($"Workflow '{workflowName}' contains duplicate participating domains.");
                workflows.Add(new(workflowName, workflowVersion, intentName, intentDescription, subjectIdentity, subjectDomain,
                    capability, Array.AsReadOnly(allowedDomains), mode, combine, maxSteps, outputEntity,
                    outputFields.AsReadOnly(), Array.AsReadOnly(subjectAnchors)));
            }
        }

        // Entries: one public name that routes an intent to the least busy workflow able to process it (first listed wins ties).
        var entries = new List<FoundgineYamlFederatedEntry>();
        var entryNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (declaration["entries"] is not null && declaration["entries"] is not JsonArray) errors.Add("Federation entries must be a list.");
        foreach (var node in declaration["entries"] as JsonArray ?? [])
        {
            if (node is not JsonObject entry) { errors.Add("Federation entries must be objects."); continue; }
            CheckFields(entry, "federation.entries[]", errors, "name", "routes");
            var entryName = Text(entry["name"]);
            if (entryName is null) { errors.Add("Federation entries require a name."); continue; }
            if (!entryNames.Add(entryName)) errors.Add($"Duplicate federation entry '{entryName}'.");
            if (workflows.Any(w => string.Equals(w.Name, entryName, StringComparison.OrdinalIgnoreCase))) errors.Add($"Entry '{entryName}' has the same name as a workflow; an entry must not route to itself.");
            var routes = new List<string>();
            if (entry["routes"] is not JsonArray routeNodes || routeNodes.Count == 0)
            { errors.Add($"Entry '{entryName}' must list at least one route."); continue; }
            foreach (var routeNode in routeNodes)
            {
                var route = Text(routeNode);
                if (route is null) { errors.Add($"Entry '{entryName}' routes must be workflow names."); continue; }
                if (routes.Contains(route, StringComparer.OrdinalIgnoreCase)) errors.Add($"Entry '{entryName}' lists route '{route}' more than once.");
                else if (!workflows.Any(w => string.Equals(w.Name, route, StringComparison.OrdinalIgnoreCase))) errors.Add($"Entry '{entryName}' routes to unknown workflow '{route}'.");
                routes.Add(route);
            }
            var routed = workflows.Where(w => routes.Contains(w.Name, StringComparer.OrdinalIgnoreCase)).ToArray();
            if (routed.Select(w => w.SubjectIdentity).Distinct(StringComparer.OrdinalIgnoreCase).Count() > 1)
                errors.Add($"Entry '{entryName}' must route to workflows that share one subject identity.");
            entries.Add(new(entryName, routes.AsReadOnly()));
        }

        if (errors.Count != 0) throw new FoundgineYamlConfigurationException(errors);
        return new(compilation.Fingerprint, domains.AsReadOnly(), identities.AsReadOnly(), relationships.AsReadOnly(), workflows.AsReadOnly())
        { Entries = entries.AsReadOnly() };
    }

    private static void CheckFields(JsonObject node, string path, List<string> errors, params string[] allowed)
    {
        var fields = allowed.ToHashSet(StringComparer.Ordinal);
        foreach (var key in node.Select(pair => pair.Key))
            if (!fields.Contains(key)) errors.Add($"Unknown field '{path}.{key}'.");
    }

    private static string Key(string? name, string? version) => $"{name}@{version}";
    private static string? Text(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text) ? text : null;
}

public sealed record FoundgineYamlFederationPlan(string ConfigurationFingerprint,
    IReadOnlyList<FoundgineYamlFederationDomain> Domains,
    IReadOnlyList<FoundgineYamlFederatedIdentity> Identities,
    IReadOnlyList<FoundgineYamlFederatedRelationship> Relationships,
    IReadOnlyList<FoundgineYamlFederatedWorkflow> Workflows)
{
    /// <summary>Public entries that route an intent to one of their workflows. Empty when none are declared.</summary>
    public IReadOnlyList<FoundgineYamlFederatedEntry> Entries { get; init; } = [];
}
/// <summary>A named entry and its routes, in declared order; the first route wins when workloads are equal.</summary>
public sealed record FoundgineYamlFederatedEntry(string Name, IReadOnlyList<string> Routes);
public sealed record FoundgineYamlFederationDomain(string Id, IReadOnlyList<FoundgineYamlModelReference> Models);
public sealed record FoundgineYamlModelReference(string Name, string Version);
public sealed record FoundgineYamlFederatedIdentity(string Name, string Canonical, string Owner, IReadOnlyList<FoundgineYamlIdentityAnchor> Anchors);
public sealed record FoundgineYamlIdentityAnchor(string Domain, string Model, string Version, string Property);
public sealed record FoundgineYamlFederatedRelationship(string Name, string Identity, string Domain, string Model, string Version, string Cardinality);

public sealed record FoundgineYamlFederationExecutionPlan(string ConfigurationFingerprint,
    FoundgineYamlFederationPlan Federation,
    IReadOnlyList<FoundgineYamlFederatedDomainExecutionBinding> Domains,
    FoundgineYamlIntegrationPlan Integrations);
public sealed record FoundgineYamlFederatedDomainExecutionBinding(string Id,
    IReadOnlyList<FoundgineYamlFederatedModelExecutionBinding> Models);
public sealed record FoundgineYamlFederatedModelExecutionBinding(string Name, string Version, string SourceKind);

public sealed record FoundgineYamlFederatedWorkflow(string Name, string Version, string IntentName, string IntentDescription,
    string SubjectIdentity, string SubjectDomain, string SubjectCapability, IReadOnlyList<string> Domains,
    string ExecutionMode, string Combine, int MaxSteps, string OutputEntity, IReadOnlyList<FoundgineYamlFederatedOutputField> OutputFields,
    IReadOnlyList<FoundgineYamlFederatedIdentityAnchor>? IdentityAnchors = null);
public sealed record FoundgineYamlFederatedOutputField(string Name, string From);
public sealed record FoundgineYamlFederatedIdentityAnchor(string Domain, string Model, string Version, string Property);
