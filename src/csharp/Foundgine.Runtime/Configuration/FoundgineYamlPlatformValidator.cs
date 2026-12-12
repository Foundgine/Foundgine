using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Declarative model platform extension of the v1 contract: model type and ownership, platform services
/// (persistence, owns, events, subscriptions, composition, cache) and the per-column storage facts.
///
/// Mirrors the Java <c>FoundgineYamlPlatformValidator</c> and <c>tools/yaml-pipeline/yaml_contract.py</c>. Semantic errors
/// read <c>[code] $.yaml.path: message</c>; the codes are asserted by the shared corpus in
/// <c>src/conformance/configuration/platform</c>. The semantic rules apply only to a document that declares a platform
/// service (a <c>services[]</c> entry without <c>kind</c>) or any model <c>ownership</c>.
/// </summary>
internal static class FoundgineYamlPlatformValidator
{
    private static readonly Regex Id = Pattern("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*");
    private static readonly Regex DbContext = Pattern("[A-Z][A-Za-z0-9]*");
    private static readonly Regex ModelReference = Pattern("[A-Za-z][A-Za-z0-9_]*@[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static readonly Regex Duration = Pattern(@"[0-9]+(?:\.[0-9]+)?(?:ms|s|m|h)");
    private static readonly Regex Placeholder = new(@"\{([^{}]*)\}", RegexOptions.CultureInvariant);
    private static readonly string[] CacheKeyPlaceholders = ["service", "model", "id"];

    /// <summary>Allowed fields of a platform service; operation services (with <c>kind</c>) keep their own list.</summary>
    internal static readonly string[] PlatformServiceFields =
        ["id", "persistence", "owns", "events", "runtimeTopic", "subscriptions", "composition", "cache"];

    internal static void Validate(JsonObject root, List<string> errors)
    {
        var before = errors.Count;
        Shape(root, errors);
        // Like the schema-then-semantic order of the reference: semantic rules assume a well-formed document.
        if (errors.Count != before || !IsPlatformDocument(root)) return;
        Semantic(root, errors);
    }

    private static bool IsPlatformDocument(JsonObject root) =>
        Items(root["services"]).Any(s => !Has(s, "kind")) || Items(root["models"]).Any(m => Has(m, "ownership"));

    // Shape (what the JSON schema enforces)

    private static void Shape(JsonObject root, List<string> errors)
    {
        foreach (var model in Items(root["models"]))
        {
            var owner = $"Model '{Text(model, "name")}'";
            if (Has(model, "type") && !IsOneOf(Get(model, "type"), "atomic", "composite"))
                errors.Add($"{owner} type must be 'atomic' or 'composite'.");
            if (Has(model, "ownership") && !Matches(Get(Get(model, "ownership"), "service"), Id))
                errors.Add($"{owner} ownership requires a service id.");
            foreach (var property in Items(Get(model, "properties")))
                if (Has(property, "references") && !Matches(Get(property, "references"), ModelReference))
                    errors.Add($"{owner} property '{Text(property, "name")}' references must be a 'Name@version' reference.");
        }
        foreach (var service in Items(root["services"]))
            if (service is JsonObject obj && !Has(obj, "kind")) PlatformService(obj, errors);
        foreach (var integration in Items(root["integrations"]))
        {
            if (Get(integration, "db") is not JsonObject db) continue;
            var path = $"Integration '{Text(integration, "id")}' db";
            foreach (var (name, facets) in Fields(db["columns"]))
            {
                if (facets is not JsonObject) continue;
                var column = $"{path}.columns.{name}";
                if (Has(facets, "name") && Text(facets, "name") is null) errors.Add($"{column}.name must be a non-empty string.");
                if (Has(facets, "valueGeneration") && !IsOneOf(Get(facets, "valueGeneration"), "identity", "none"))
                    errors.Add($"{column}.valueGeneration must be 'identity' or 'none'.");
            }
            if (db.ContainsKey("identity"))
            {
                var identity = db["identity"];
                if (identity is not JsonObject || !IsOneOf(Get(identity, "strategy"), "identity-map"))
                    errors.Add($"{path}.identity requires strategy 'identity-map'.");
                else if (Has(identity, "scope") && !IsOneOf(Get(identity, "scope"), "unit-of-work"))
                    errors.Add($"{path}.identity.scope must be 'unit-of-work'.");
            }
            if (db.ContainsKey("concurrency"))
            {
                var concurrency = db["concurrency"];
                if (concurrency is not JsonObject || Text(concurrency, "property") is null)
                    errors.Add($"{path}.concurrency requires a property.");
                else if (Has(concurrency, "column") && Text(concurrency, "column") is null)
                    errors.Add($"{path}.concurrency.column must be a non-empty string.");
            }
        }
    }

    private static void PlatformService(JsonObject service, List<string> errors)
    {
        var label = $"Service '{Text(service, "id")}'";
        if (service["persistence"] is not JsonObject persistence) errors.Add($"{label} requires persistence with asset and dbContext.");
        else
        {
            if (!Matches(persistence["asset"], Id)) errors.Add($"{label} persistence.asset must be an asset id.");
            if (!Matches(persistence["dbContext"], DbContext)) errors.Add($"{label} persistence.dbContext must be a type name such as OrderDbContext.");
            if (persistence.ContainsKey("inbox") && (persistence["inbox"] is not JsonObject inbox || Text(inbox, "table") is null))
                errors.Add($"{label} persistence.inbox requires a table.");
        }
        if (service["owns"] is not JsonArray owns) errors.Add($"{label} requires an owns list.");
        else
        {
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (var owned in owns)
            {
                if (!Matches(owned, ModelReference)) errors.Add($"{label} owns entries must be 'Name@version' references.");
                else if (!seen.Add(owned!.GetValue<string>())) errors.Add($"{label} owns '{owned}' more than once.");
            }
        }
        if (service.ContainsKey("events"))
        {
            var events = service["events"];
            if (events is not JsonObject || Text(events, "topic") is null || !IsOneOf(Get(events, "publishing"), "transactional-outbox"))
                errors.Add($"{label} events requires a topic and publishing 'transactional-outbox'.");
        }
        if (service.ContainsKey("runtimeTopic") && Text(service, "runtimeTopic") is null) errors.Add($"{label} runtimeTopic must be a non-empty string.");
        if (service.ContainsKey("subscriptions"))
        {
            if (service["subscriptions"] is not JsonArray subscriptions) errors.Add($"{label} subscriptions must be a list.");
            else foreach (var subscription in subscriptions)
                if (subscription is not JsonObject || !Matches(Get(subscription, "model"), ModelReference)
                    || !Matches(Get(subscription, "from"), Id) || !Matches(Get(subscription, "consumerGroup"), Id))
                    errors.Add($"{label} subscription requires model (Name@version), from and consumerGroup.");
        }
        if (service.ContainsKey("composition"))
        {
            var composition = service["composition"];
            if (composition is not JsonObject || !Matches(Get(composition, "model"), ModelReference)
                || !IsOneOf(Get(composition, "initialLoad"), "snapshot") || !IsOneOf(Get(composition, "incremental"), "events"))
                errors.Add($"{label} composition requires model, initialLoad 'snapshot' and incremental 'events'.");
            else
            {
                if (Has(composition, "deletionPropagation") && !IsBool(Get(composition, "deletionPropagation")))
                    errors.Add($"{label} composition.deletionPropagation must be a boolean.");
                if (Has(composition, "reconciliation"))
                {
                    var reconciliation = Get(composition, "reconciliation");
                    if (reconciliation is not JsonObject || !IsBool(Get(reconciliation, "enabled")))
                        errors.Add($"{label} composition.reconciliation requires a boolean enabled.");
                    else if (Has(reconciliation, "interval") && !Matches(Get(reconciliation, "interval"), Duration))
                        errors.Add($"{label} composition.reconciliation.interval must be a duration such as 15m.");
                }
                if (Has(composition, "completeness"))
                {
                    var completeness = Get(composition, "completeness");
                    if (completeness is not JsonObject || !Matches(Get(completeness, "timeout"), Duration)
                        || !IsOneOf(Get(completeness, "onTimeout"), "mark-incomplete", "discard"))
                        errors.Add($"{label} composition.completeness requires a timeout duration and onTimeout mark-incomplete|discard.");
                }
                if (Has(composition, "parts"))
                {
                    if (Get(composition, "parts") is not JsonArray { Count: > 0 } parts) errors.Add($"{label} composition.parts must be a non-empty list.");
                    else foreach (var part in parts) CompositionPartShape(label, part, errors);
                    if (!Has(composition, "completeness")) errors.Add($"{label} composition.parts requires composition.completeness.");
                }
            }
        }
        if (service.ContainsKey("cache"))
        {
            var cache = service["cache"];
            if (cache is not JsonObject || !IsOneOf(Get(cache, "provider"), "redis")
                || !IsOneOf(Get(cache, "strategy"), "refresh-after-commit", "invalidate-after-commit") || Text(cache, "key") is null)
                errors.Add($"{label} cache requires provider 'redis', strategy refresh-after-commit|invalidate-after-commit and a key.");
        }
    }

    private static void CompositionPartShape(string label, JsonNode? part, List<string> errors)
    {
        if (part is not JsonObject || !Matches(Get(part, "model"), ModelReference))
        {
            errors.Add($"{label} composition part requires model (Name@version).");
            return;
        }
        var model = Text(part, "model");
        if (Has(part, "required") && !IsBool(Get(part, "required")))
            errors.Add($"{label} composition part '{model}' required must be a boolean.");
        var join = Has(part, "joinProperty");
        var via = Has(part, "via");
        if (join == via)
        {
            errors.Add($"{label} composition part '{model}' requires exactly one of joinProperty and via.");
            return;
        }
        if (join && Text(part, "joinProperty") is null)
            errors.Add($"{label} composition part '{model}' joinProperty must be a non-empty string.");
        if (via && (Get(part, "via") is not JsonObject through || !Matches(through["part"], ModelReference) || Text(through, "property") is null))
            errors.Add($"{label} composition part '{model}' via requires part (Name@version) and property.");
    }

    // Semantics (platform_errors)

    private static string Err(string code, string path, string message) => $"[{code}] {path}: {message}";

    private static string Identity(JsonNode? model) => $"{Text(model, "name")}@{Text(model, "version")}";

    private static void Semantic(JsonObject root, List<string> errors)
    {
        var modelList = Items(root["models"]).ToArray();
        var models = new Dictionary<string, JsonNode?>(StringComparer.Ordinal);
        foreach (var model in modelList) models[Identity(model)] = model;
        var assetIds = Items(root["assets"]).Select(a => Text(a, "id") ?? "").ToHashSet(StringComparer.Ordinal);

        // Platform services in declaration order, and the ids of operation services (those with kind).
        var serviceList = Items(root["services"]).ToArray();
        var platform = new OrderedMap<(int Index, JsonNode? Service)>();
        var operationIds = new HashSet<string>(StringComparer.Ordinal);
        for (var i = 0; i < serviceList.Length; i++)
        {
            var id = Text(serviceList[i], "id") ?? "";
            if (Has(serviceList[i], "kind")) operationIds.Add(id);
            else platform.Set(id, (i, serviceList[i]));
        }

        var seenServiceIds = new HashSet<string>(StringComparer.Ordinal);
        for (var i = 0; i < serviceList.Length; i++)
        {
            if (Has(serviceList[i], "kind")) continue;
            var id = Text(serviceList[i], "id") ?? "";
            if (!seenServiceIds.Add(id) || operationIds.Contains(id))
                errors.Add(Err("duplicate-service-id", $"$.services[{i}].id", $"service id '{id}' is declared more than once."));
        }

        // Models: type, ownership, references.
        var ownerOf = new OrderedMap<string>();
        for (var i = 0; i < modelList.Length; i++)
        {
            var model = modelList[i];
            var ident = Identity(model);
            if (!Has(model, "type"))
                errors.Add(Err("model-missing-type", $"$.models[{i}]", $"model '{ident}' must declare type: atomic | composite."));
            if (!Has(model, "ownership"))
                errors.Add(Err("model-missing-ownership", $"$.models[{i}]", $"model '{ident}' must declare ownership.service."));
            else
            {
                var owner = Text(Get(model, "ownership"), "service") ?? "";
                ownerOf.Set(ident, owner);
                if (!platform.ContainsKey(owner))
                    errors.Add(Err("ownership-unknown-service", $"$.models[{i}].ownership.service", $"model '{ident}' is owned by unknown service '{owner}'."));
            }
            var properties = Items(Get(model, "properties")).ToArray();
            for (var j = 0; j < properties.Length; j++)
                if (Text(properties[j], "references") is { } reference && !models.ContainsKey(reference))
                    errors.Add(Err("reference-unknown-model", $"$.models[{i}].properties[{j}].references", $"references unknown model '{reference}'."));
        }

        // Services: persistence, owns, topics, subscriptions, composition, cache.
        var assetUsers = new Dictionary<string, string>(StringComparer.Ordinal);
        var dbContexts = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var (sid, (index, service)) in platform.Entries)
        {
            var path = $"$.services[{index}]";
            var asset = Text(Get(service, "persistence"), "asset") ?? "";
            if (!assetIds.Contains(asset))
                errors.Add(Err("unknown-persistence-asset", path + ".persistence.asset", $"service '{sid}' references unknown asset '{asset}'."));
            else if (assetUsers.TryGetValue(asset, out var user))
                errors.Add(Err("shared-persistence-asset", path + ".persistence.asset", $"asset '{asset}' is already the persistence of service '{user}'; services never share a database."));
            else assetUsers[asset] = sid;
            var context = Text(Get(service, "persistence"), "dbContext") ?? "";
            if (dbContexts.TryGetValue(context, out var contextUser))
                errors.Add(Err("duplicate-dbcontext", path + ".persistence.dbContext", $"DbContext '{context}' is already used by service '{contextUser}'."));
            dbContexts.TryAdd(context, sid);

            var owns = Items(Get(service, "owns")).Select(x => x!.GetValue<string>()).ToArray();
            for (var j = 0; j < owns.Length; j++)
            {
                if (!models.ContainsKey(owns[j]))
                    errors.Add(Err("owns-unknown-model", $"{path}.owns[{j}]", $"service '{sid}' owns unknown model '{owns[j]}'."));
                else if (ownerOf.Get(owns[j]) != sid)
                    errors.Add(Err("owns-conflicts-with-ownership", $"{path}.owns[{j}]", $"service '{sid}' lists '{owns[j]}' but the model declares owner '{ownerOf.Get(owns[j]) ?? "None"}'."));
            }
            foreach (var (ident, owner) in ownerOf.Entries)
                if (owner == sid && !owns.Contains(ident, StringComparer.Ordinal))
                    errors.Add(Err("owns-missing-model", path + ".owns", $"model '{ident}' declares owner '{sid}' but the service does not list it in owns."));

            if (Has(service, "events") && Text(Get(service, "events"), "topic") != $"foundgine.api.{sid}.events")
                errors.Add(Err("invalid-topic-name", path + ".events.topic", $"must be 'foundgine.api.{sid}.events'."));
            if (Has(service, "runtimeTopic") && Text(service, "runtimeTopic") != $"foundgine.api.{sid}.runtime")
                errors.Add(Err("invalid-topic-name", path + ".runtimeTopic", $"must be 'foundgine.api.{sid}.runtime'."));

            var subscribed = new HashSet<string>(StringComparer.Ordinal);
            var subscriptions = Items(Get(service, "subscriptions")).ToArray();
            for (var j = 0; j < subscriptions.Length; j++)
            {
                var subPath = $"{path}.subscriptions[{j}]";
                var model = Text(subscriptions[j], "model") ?? "";
                var from = Text(subscriptions[j], "from") ?? "";
                if (!subscribed.Add(model))
                    errors.Add(Err("duplicate-subscription", subPath + ".model", $"model '{model}' is subscribed more than once."));
                if (!models.ContainsKey(model))
                    errors.Add(Err("subscription-unknown-model", subPath + ".model", $"unknown model '{model}'."));
                if (!platform.ContainsKey(from))
                    errors.Add(Err("subscription-unknown-service", subPath + ".from", $"unknown service '{from}'."));
                else if (from == sid)
                    errors.Add(Err("subscription-from-self", subPath + ".from", "a service cannot subscribe to its own events."));
                else if (models.ContainsKey(model) && ownerOf.Get(model) != from)
                    errors.Add(Err("subscription-source-not-owner", subPath + ".from", $"service '{from}' does not own '{model}' (owner: '{ownerOf.Get(model) ?? "None"}')."));
            }

            if (Has(service, "composition"))
            {
                var composition = Get(service, "composition");
                var compositionPath = path + ".composition";
                var target = Text(composition, "model") ?? "";
                if (!models.TryGetValue(target, out var targetModel) || ownerOf.Get(target) != sid)
                    errors.Add(Err("composition-model-not-owned", compositionPath + ".model", $"service '{sid}' composes '{target}' but does not own it."));
                else if (Text(targetModel, "type") != "composite")
                    errors.Add(Err("composition-model-not-composite", compositionPath + ".model", $"'{target}' must be type: composite."));
                if (subscriptions.Length == 0)
                    errors.Add(Err("composition-without-sources", compositionPath, "a composition needs at least one subscription to a model another service owns."));
                var reconciliation = Get(composition, "reconciliation");
                if (IsTrue(Get(reconciliation, "enabled")) && !Has(reconciliation, "interval"))
                    errors.Add(Err("reconciliation-missing-interval", compositionPath + ".reconciliation", "an enabled reconciliation requires interval."));
                CompositionParts(composition, compositionPath, path, service, models, errors);
            }

            if (Has(service, "cache"))
            {
                var placeholders = new SortedSet<string>(
                    Placeholder.Matches(Text(Get(service, "cache"), "key") ?? "").Select(m => m.Groups[1].Value), StringComparer.Ordinal);
                foreach (var unknown in placeholders.Where(p => !CacheKeyPlaceholders.Contains(p)))
                    errors.Add(Err("cache-key-unknown-placeholder", path + ".cache.key", $"unknown placeholder '{{{unknown}}}'; allowed: ['id', 'model', 'service']."));
                if (!placeholders.Contains("id"))
                    errors.Add(Err("cache-key-missing-id", path + ".cache.key", "the key must contain {id}."));
            }
        }

        // Every composite model is composed by exactly its owning service.
        for (var i = 0; i < modelList.Length; i++)
        {
            var ident = Identity(modelList[i]);
            if (Text(modelList[i], "type") != "composite" || ownerOf.Get(ident) is not { } ownerId || !platform.ContainsKey(ownerId)) continue;
            var owner = platform.Get(ownerId).Service;
            if (Text(Get(owner, "composition"), "model") != ident)
                errors.Add(Err("composite-model-without-composition", $"$.models[{i}]", $"composite model '{ident}' needs a composition block on service '{Text(owner, "id")}'."));
        }

        // Composition dependencies between services must be acyclic.
        var edges = new SortedDictionary<string, SortedSet<string>>(StringComparer.Ordinal);
        foreach (var (sid, (_, service)) in platform.Entries)
        {
            if (!Has(service, "composition")) continue;
            foreach (var sub in Items(Get(service, "subscriptions")))
                if (ownerOf.Get(Text(sub, "model") ?? "") is { } owner && owner != sid)
                {
                    if (!edges.TryGetValue(sid, out var targets)) edges[sid] = targets = new SortedSet<string>(StringComparer.Ordinal);
                    targets.Add(owner);
                }
        }
        if (CompositionCycle(edges) is { } cycle)
            errors.Add(Err("composite-cycle", "$.services", $"composition dependency cycle: {string.Join(" -> ", cycle)}."));

        // Db integrations: the owning service's asset and storage facts against model properties.
        var integrations = Items(root["integrations"]).ToArray();
        for (var i = 0; i < integrations.Length; i++)
        {
            var ident = Text(integrations[i], "model") ?? "";
            if (Text(integrations[i], "kind") != "db" || !models.TryGetValue(ident, out var model)) continue;
            var db = Get(integrations[i], "db");
            var path = $"$.integrations[{i}].db";
            if (ownerOf.Get(ident) is { } ownerId && platform.ContainsKey(ownerId))
            {
                var owner = platform.Get(ownerId).Service;
                var asset = Text(Get(owner, "persistence"), "asset");
                if (Text(db, "connectionRef") != asset)
                    errors.Add(Err("integration-asset-differs-from-owner", path + ".connectionRef", $"model '{ident}' is owned by '{ownerId}' whose persistence asset is '{asset}', not '{Text(db, "connectionRef")}'."));
            }
            var properties = Items(Get(model, "properties")).Select(p => Text(p, "name") ?? "").ToHashSet(StringComparer.Ordinal);

            PropertyList(path + ".key", Get(db, "key"), properties, ident, errors);
            foreach (var (column, _) in Fields(Get(db, "columns")))
                if (!properties.Contains(column))
                    errors.Add(Err("storage-unknown-property", $"{path}.columns.{column}", $"'{column}' is not a property of model '{ident}'."));
            foreach (var section in new[] { "indexes", "foreignKeys" })
            {
                var entries = Items(Get(db, section)).ToArray();
                for (var k = 0; k < entries.Length; k++)
                    PropertyList($"{path}.{section}[{k}].properties", Get(entries[k], "properties"), properties, ident, errors);
            }
            var physical = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var (column, facets) in Fields(Get(db, "columns")))
            {
                if (Text(facets, "name") is not { } name) continue;
                if (physical.TryGetValue(name, out var first))
                    errors.Add(Err("duplicate-column-name", $"{path}.columns.{column}.name", $"column name '{name}' is already used by '{first}'."));
                else physical[name] = column;
            }
        }
    }

    /// <summary>
    /// Inbox-gated composition: the first insert of a composite waits for every required part, while an existing
    /// composite row is updated immediately, so completeness only ever gates insertions.
    /// </summary>
    private static void CompositionParts(JsonNode? composition, string path, string servicePath, JsonNode? service,
        Dictionary<string, JsonNode?> models, List<string> errors)
    {
        if (Get(composition, "parts") is not JsonArray { Count: > 0 } parts) return;
        var declared = new HashSet<string>(StringComparer.Ordinal);
        var subscribed = Items(Get(service, "subscriptions")).Select(s => Text(s, "model") ?? "").ToHashSet(StringComparer.Ordinal);
        for (var k = 0; k < parts.Count; k++)
        {
            var partPath = $"{path}.parts[{k}]";
            var partModel = Text(parts[k], "model") ?? "";
            if (!declared.Add(partModel))
                errors.Add(Err("duplicate-composition-part", partPath + ".model", $"part '{partModel}' is declared more than once."));
            if (!models.TryGetValue(partModel, out var model))
            {
                errors.Add(Err("composition-part-unknown-model", partPath + ".model", $"unknown model '{partModel}'."));
                continue;
            }
            if (!subscribed.Contains(partModel))
                errors.Add(Err("composition-part-not-subscribed", partPath + ".model", $"part '{partModel}' is not among the service's subscriptions."));
            if (Text(parts[k], "joinProperty") is { } join && FindProperty(model, join) is null)
                errors.Add(Err("composition-part-unknown-property", partPath + ".joinProperty", $"'{join}' is not a property of model '{partModel}'."));
        }
        var anyRequired = false;
        for (var k = 0; k < parts.Count; k++)
        {
            var part = parts[k];
            if (!Has(part, "required") || IsTrue(Get(part, "required"))) anyRequired = true;
            if (!Has(part, "via")) continue;
            var via = Get(part, "via");
            var viaPath = $"{path}.parts[{k}].via";
            var viaPart = Text(via, "part") ?? "";
            if (viaPart == Text(part, "model") || !declared.Contains(viaPart) || !models.TryGetValue(viaPart, out var viaModel))
            {
                errors.Add(Err("composition-via-unknown-part", viaPath + ".part", $"via part '{viaPart}' must be another declared part."));
                continue;
            }
            var through = FindProperty(viaModel, Text(via, "property"));
            if (through is null)
                errors.Add(Err("composition-part-unknown-property", viaPath + ".property", $"'{Text(via, "property")}' is not a property of model '{viaPart}'."));
            else if (Text(through, "references") != Text(part, "model"))
                errors.Add(Err("composition-via-not-reference", viaPath + ".property", $"'{Text(via, "property")}' on '{viaPart}' does not reference '{Text(part, "model")}'."));
        }
        if (!anyRequired)
            errors.Add(Err("composition-no-required-part", path + ".parts", "at least one part must be required, otherwise nothing gates the first insert."));
        if (!Has(Get(service, "persistence"), "inbox"))
            errors.Add(Err("composition-parts-missing-inbox", servicePath + ".persistence", "a composition with parts needs persistence.inbox so received events are recorded before the composite is written."));
    }

    private static JsonNode? FindProperty(JsonNode? model, string? name) =>
        name is null ? null : Items(Get(model, "properties")).FirstOrDefault(p => Text(p, "name") == name);

    private static void PropertyList(string path, JsonNode? names, HashSet<string> properties, string ident, List<string> errors)
    {
        var list = Items(names).ToArray();
        for (var k = 0; k < list.Length; k++)
        {
            var name = list[k]?.ToString() ?? "";
            if (!properties.Contains(name))
                errors.Add(Err("storage-unknown-property", $"{path}[{k}]", $"'{name}' is not a property of model '{ident}'."));
        }
    }

    private static List<string>? CompositionCycle(SortedDictionary<string, SortedSet<string>> edges)
    {
        var state = new Dictionary<string, int>(StringComparer.Ordinal);
        var stack = new List<string>();
        List<string>? Visit(string node)
        {
            state[node] = 1;
            stack.Add(node);
            foreach (var target in edges.TryGetValue(node, out var targets) ? targets : [])
            {
                if (!state.TryGetValue(target, out var seen))
                {
                    if (Visit(target) is { } found) return found;
                }
                else if (seen == 1) return [.. stack.Skip(stack.IndexOf(target)), target];
            }
            stack.RemoveAt(stack.Count - 1);
            state[node] = 2;
            return null;
        }
        foreach (var start in edges.Keys)
            if (!state.ContainsKey(start) && Visit(start) is { } cycle) return cycle;
        return null;
    }

    /// <summary>A dictionary that keeps declaration order, so errors are reported in the same order as Java.</summary>
    private sealed class OrderedMap<TValue>
    {
        private readonly List<string> _keys = [];
        private readonly Dictionary<string, TValue> _values = new(StringComparer.Ordinal);
        public void Set(string key, TValue value)
        {
            if (!_values.ContainsKey(key)) _keys.Add(key);
            _values[key] = value;
        }
        public bool ContainsKey(string key) => _values.ContainsKey(key);
        public TValue? Get(string key) => _values.GetValueOrDefault(key);
        public IEnumerable<(string, TValue)> Entries => _keys.Select(k => (k, _values[k]));
    }

    // Null-safe JSON access, matching Jackson's path() semantics.

    private static Regex Pattern(string body) => new(@"\A(?:" + body + @")\z", RegexOptions.CultureInvariant);
    private static JsonNode? Get(JsonNode? node, string field) => (node as JsonObject)?[field];
    private static bool Has(JsonNode? node, string field) => node is JsonObject obj && obj.ContainsKey(field);
    private static IEnumerable<JsonNode?> Items(JsonNode? node) => node as JsonArray ?? Enumerable.Empty<JsonNode?>();
    private static IEnumerable<KeyValuePair<string, JsonNode?>> Fields(JsonNode? node) =>
        node as JsonObject ?? Enumerable.Empty<KeyValuePair<string, JsonNode?>>();
    private static string? Text(JsonNode? node, string field) =>
        Get(node, field) is JsonValue value && value.TryGetValue<string>(out var text) && !string.IsNullOrWhiteSpace(text) ? text : null;
    private static bool Matches(JsonNode? value, Regex pattern) =>
        value is JsonValue v && v.TryGetValue<string>(out var text) && pattern.IsMatch(text);
    private static bool IsOneOf(JsonNode? value, params string[] allowed) =>
        value is JsonValue v && v.TryGetValue<string>(out var text) && allowed.Contains(text, StringComparer.Ordinal);
    private static bool IsBool(JsonNode? value) => value?.GetValueKind() is JsonValueKind.True or JsonValueKind.False;
    private static bool IsTrue(JsonNode? value) => value?.GetValueKind() == JsonValueKind.True;
}
