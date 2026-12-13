using System.Text.RegularExpressions;
using D = Foundgine.Federation.FederationDefinitions;

namespace Foundgine.Federation;

/// <summary>
/// The declarative model platform rules the federation enforces, ported rule for rule from platform_errors in
/// tools/yaml-pipeline/yaml_contract.py and from the Java PlatformRules (everything except the db-integration rules, which apply
/// to `integrations:` the federation does not declare). Same order, reason codes, paths and message text. Active when
/// enterprise.yaml declares a `services` file. The YAML reader keeps scalars as strings, so booleans are "true" and "false".
/// UNCOMPILED: written without a .NET SDK in the sandbox.
/// </summary>
internal static partial class PlatformRules
{
    private static readonly string[] CachePlaceholders = ["id", "model", "service"];

    [GeneratedRegex(@"\{([^{}]*)\}")]
    private static partial Regex Placeholder();

    public static List<string> Check(string root, Dictionary<string, object?> enterprise, IReadOnlyList<Dictionary<string, object?>> domainRefs)
    {
        var errors = new List<string>();
        if (enterprise.GetValueOrDefault("services") is null) return errors;
        var servicesDoc = D.Map(D.Read(Path.Combine(root, D.Req(enterprise, "services"))), "services");
        var modelList = new List<Dictionary<string, object?>>();
        foreach (var reference in domainRefs)
            modelList.AddRange(D.Maps(D.Map(D.Read(Path.Combine(root, D.Req(reference, "path"), "model.yaml")), "model.yaml").GetValueOrDefault("models"), "models"));
        modelList.AddRange(D.Maps(servicesDoc.GetValueOrDefault("models"), "models"));
        var models = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal);
        foreach (var m in modelList) models[Ident(m)] = m;

        var assetIds = D.Maps(servicesDoc.GetValueOrDefault("assets"), "assets").Select(a => D.Req(a, "id")).ToHashSet(StringComparer.Ordinal);
        var services = D.Maps(servicesDoc.GetValueOrDefault("services"), "services");
        var platform = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal);
        foreach (var s in services) platform[D.Req(s, "id")] = s;

        var seen = new HashSet<string>(StringComparer.Ordinal);
        for (var i = 0; i < services.Count; i++)
        {
            var id = D.Req(services[i], "id");
            if (!seen.Add(id)) errors.Add(E("duplicate-service-id", $"$.services[{i}].id", $"service id '{id}' is declared more than once."));
        }

        var ownerKeys = new List<string>();
        var ownerOf = new Dictionary<string, string>(StringComparer.Ordinal);
        for (var i = 0; i < modelList.Count; i++)
        {
            var m = modelList[i];
            var ident = Ident(m);
            if (!m.ContainsKey("type")) errors.Add(E("model-missing-type", $"$.models[{i}]", $"model '{ident}' must declare type: atomic | composite."));
            var ownership = m.GetValueOrDefault("ownership");
            if (ownership is null) errors.Add(E("model-missing-ownership", $"$.models[{i}]", $"model '{ident}' must declare ownership.service."));
            else
            {
                var service = D.Req(D.Map(ownership, "ownership"), "service");
                if (!ownerOf.ContainsKey(ident)) ownerKeys.Add(ident);
                ownerOf[ident] = service;
                if (!platform.ContainsKey(service))
                    errors.Add(E("ownership-unknown-service", $"$.models[{i}].ownership.service", $"model '{ident}' is owned by unknown service '{service}'."));
            }
            var props = D.Maps(m.GetValueOrDefault("properties"), "properties");
            for (var j = 0; j < props.Count; j++)
                if (props[j].GetValueOrDefault("references") is string r && r.Length > 0 && !models.ContainsKey(r))
                    errors.Add(E("reference-unknown-model", $"$.models[{i}].properties[{j}].references", $"references unknown model '{r}'."));
        }

        var assetUsers = new Dictionary<string, string>(StringComparer.Ordinal);
        var dbContexts = new Dictionary<string, string>(StringComparer.Ordinal);
        for (var i = 0; i < services.Count; i++)
        {
            var s = services[i];
            var sid = D.Req(s, "id");
            var baseline = $"$.services[{i}]";
            var persistence = D.Map(s.GetValueOrDefault("persistence"), $"service '{sid}' persistence");
            var asset = D.Req(persistence, "asset");
            if (!assetIds.Contains(asset)) errors.Add(E("unknown-persistence-asset", baseline + ".persistence.asset", $"service '{sid}' references unknown asset '{asset}'."));
            else if (assetUsers.TryGetValue(asset, out var user))
                errors.Add(E("shared-persistence-asset", baseline + ".persistence.asset", $"asset '{asset}' is already the persistence of service '{user}'; services never share a database."));
            else assetUsers[asset] = sid;
            var context = D.Req(persistence, "dbContext");
            if (dbContexts.TryGetValue(context, out var existing))
                errors.Add(E("duplicate-dbcontext", baseline + ".persistence.dbContext", $"DbContext '{context}' is already used by service '{existing}'."));
            dbContexts.TryAdd(context, sid);

            var owns = D.Strings(s.GetValueOrDefault("owns")).ToList();
            for (var j = 0; j < owns.Count; j++)
            {
                var ident = owns[j];
                if (!models.ContainsKey(ident)) errors.Add(E("owns-unknown-model", $"{baseline}.owns[{j}]", $"service '{sid}' owns unknown model '{ident}'."));
                else if (ownerOf.GetValueOrDefault(ident) != sid)
                    errors.Add(E("owns-conflicts-with-ownership", $"{baseline}.owns[{j}]", $"service '{sid}' lists '{ident}' but the model declares owner '{None(ownerOf.GetValueOrDefault(ident))}'."));
            }
            foreach (var ident in ownerKeys)
                if (ownerOf[ident] == sid && !owns.Contains(ident))
                    errors.Add(E("owns-missing-model", baseline + ".owns", $"model '{ident}' declares owner '{sid}' but the service does not list it in owns."));

            if (s.GetValueOrDefault("events") is not null)
            {
                var topic = D.Req(D.Map(s["events"], "events"), "topic");
                if (topic != $"foundgine.api.{sid}.events") errors.Add(E("invalid-topic-name", baseline + ".events.topic", $"must be 'foundgine.api.{sid}.events'."));
            }
            if (s.ContainsKey("runtimeTopic") && s["runtimeTopic"] as string != $"foundgine.api.{sid}.runtime")
                errors.Add(E("invalid-topic-name", baseline + ".runtimeTopic", $"must be 'foundgine.api.{sid}.runtime'."));

            var subscriptions = D.Maps(s.GetValueOrDefault("subscriptions"), "subscriptions");
            var subscribed = new HashSet<string>(StringComparer.Ordinal);
            for (var j = 0; j < subscriptions.Count; j++)
            {
                var path = $"{baseline}.subscriptions[{j}]";
                var model = D.Req(subscriptions[j], "model");
                var from = D.Req(subscriptions[j], "from");
                if (subscribed.Contains(model)) errors.Add(E("duplicate-subscription", path + ".model", $"model '{model}' is subscribed more than once."));
                subscribed.Add(model);
                if (!models.ContainsKey(model)) errors.Add(E("subscription-unknown-model", path + ".model", $"unknown model '{model}'."));
                if (!platform.ContainsKey(from)) errors.Add(E("subscription-unknown-service", path + ".from", $"unknown service '{from}'."));
                else if (from == sid) errors.Add(E("subscription-from-self", path + ".from", "a service cannot subscribe to its own events."));
                else if (models.ContainsKey(model) && ownerOf.GetValueOrDefault(model) != from)
                    errors.Add(E("subscription-source-not-owner", path + ".from", $"service '{from}' does not own '{model}' (owner: '{None(ownerOf.GetValueOrDefault(model))}')."));
            }

            if (s.GetValueOrDefault("composition") is not null) Composition(errors, s, sid, baseline, persistence, subscriptions, models, ownerOf);

            if (s.GetValueOrDefault("cache") is not null)
            {
                var key = D.Req(D.Map(s["cache"], "cache"), "key");
                var placeholders = Placeholder().Matches(key).Select(x => x.Groups[1].Value).Distinct().OrderBy(x => x, StringComparer.Ordinal).ToList();
                foreach (var unknown in placeholders)
                    if (!CachePlaceholders.Contains(unknown))
                        errors.Add(E("cache-key-unknown-placeholder", baseline + ".cache.key", $"unknown placeholder '{{{unknown}}}'; allowed: ['id', 'model', 'service']."));
                if (!placeholders.Contains("id")) errors.Add(E("cache-key-missing-id", baseline + ".cache.key", "the key must contain {id}."));
            }
        }

        for (var i = 0; i < modelList.Count; i++)
        {
            var ident = Ident(modelList[i]);
            if (modelList[i].GetValueOrDefault("type") as string != "composite") continue;
            if (platform.GetValueOrDefault(ownerOf.GetValueOrDefault(ident) ?? "") is not { } owner) continue;
            var composition = owner.GetValueOrDefault("composition") is null ? new Dictionary<string, object?>() : D.Map(owner["composition"], "composition");
            if (composition.GetValueOrDefault("model") as string != ident)
                errors.Add(E("composite-model-without-composition", $"$.models[{i}]", $"composite model '{ident}' needs a composition block on service '{D.Req(owner, "id")}'."));
        }

        var edges = new SortedDictionary<string, SortedSet<string>>(StringComparer.Ordinal);
        foreach (var s in services)
        {
            if (s.GetValueOrDefault("composition") is null) continue;
            var sid = D.Req(s, "id");
            foreach (var sub in D.Maps(s.GetValueOrDefault("subscriptions"), "subscriptions"))
                if (ownerOf.GetValueOrDefault(D.Req(sub, "model")) is { } owner && owner != sid)
                {
                    if (!edges.TryGetValue(sid, out var set)) edges[sid] = set = new SortedSet<string>(StringComparer.Ordinal);
                    set.Add(owner);
                }
        }
        if (Cycle(edges) is { } cycle) errors.Add(E("composite-cycle", "$.services", "composition dependency cycle: " + string.Join(" -> ", cycle) + "."));
        return errors;
    }

    private static void Composition(List<string> errors, Dictionary<string, object?> s, string sid, string baseline, Dictionary<string, object?> persistence,
        List<Dictionary<string, object?>> subscriptions, Dictionary<string, Dictionary<string, object?>> models, Dictionary<string, string> ownerOf)
    {
        var composition = D.Map(s["composition"], "composition");
        var path = baseline + ".composition";
        var compositionModel = D.Req(composition, "model");
        if (!models.TryGetValue(compositionModel, out var target) || ownerOf.GetValueOrDefault(compositionModel) != sid)
            errors.Add(E("composition-model-not-owned", path + ".model", $"service '{sid}' composes '{compositionModel}' but does not own it."));
        else if (target.GetValueOrDefault("type") as string != "composite")
            errors.Add(E("composition-model-not-composite", path + ".model", $"'{compositionModel}' must be type: composite."));
        if (subscriptions.Count == 0)
            errors.Add(E("composition-without-sources", path, "a composition needs at least one subscription to a model another service owns."));
        var reconciliation = composition.GetValueOrDefault("reconciliation") is null ? new Dictionary<string, object?>() : D.Map(composition["reconciliation"], "reconciliation");
        if (reconciliation.GetValueOrDefault("enabled") as string == "true" && !reconciliation.ContainsKey("interval"))
            errors.Add(E("reconciliation-missing-interval", path + ".reconciliation", "an enabled reconciliation requires interval."));

        var parts = D.Maps(composition.GetValueOrDefault("parts"), "parts");
        if (parts.Count == 0) return;
        var declared = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal);
        var subscribedModels = subscriptions.Select(x => D.Req(x, "model")).ToHashSet(StringComparer.Ordinal);
        for (var k = 0; k < parts.Count; k++)
        {
            var ppath = $"{path}.parts[{k}]";
            var partModel = D.Req(parts[k], "model");
            if (declared.ContainsKey(partModel)) errors.Add(E("duplicate-composition-part", ppath + ".model", $"part '{partModel}' is declared more than once."));
            declared.TryAdd(partModel, parts[k]);
            if (!models.TryGetValue(partModel, out var model))
            {
                errors.Add(E("composition-part-unknown-model", ppath + ".model", $"unknown model '{partModel}'."));
                continue;
            }
            if (!subscribedModels.Contains(partModel))
                errors.Add(E("composition-part-not-subscribed", ppath + ".model", $"part '{partModel}' is not among the service's subscriptions."));
            if (parts[k].GetValueOrDefault("joinProperty") is { } join && !D.Maps(model.GetValueOrDefault("properties"), "properties").Any(p => (p.GetValueOrDefault("name") as string) == join as string))
                errors.Add(E("composition-part-unknown-property", ppath + ".joinProperty", $"'{join}' is not a property of model '{partModel}'."));
        }
        for (var k = 0; k < parts.Count; k++)
        {
            if (parts[k].GetValueOrDefault("via") is null) continue;
            var via = D.Map(parts[k]["via"], "via");
            var ppath = $"{path}.parts[{k}].via";
            var partModel = D.Req(parts[k], "model");
            var viaPart = D.Req(via, "part");
            if (viaPart == partModel || !declared.ContainsKey(viaPart) || !models.ContainsKey(viaPart))
            {
                errors.Add(E("composition-via-unknown-part", ppath + ".part", $"via part '{viaPart}' must be another declared part."));
                continue;
            }
            var viaProperty = D.Req(via, "property");
            var through = D.Maps(models[viaPart].GetValueOrDefault("properties"), "properties").FirstOrDefault(p => (p.GetValueOrDefault("name") as string) == viaProperty);
            if (through is null) errors.Add(E("composition-part-unknown-property", ppath + ".property", $"'{viaProperty}' is not a property of model '{viaPart}'."));
            else if (through.GetValueOrDefault("references") as string != partModel)
                errors.Add(E("composition-via-not-reference", ppath + ".property", $"'{viaProperty}' on '{viaPart}' does not reference '{partModel}'."));
        }
        if (!parts.Any(p => p.GetValueOrDefault("required") as string != "false"))
            errors.Add(E("composition-no-required-part", path + ".parts", "at least one part must be required, otherwise nothing gates the first insert."));
        if (!persistence.ContainsKey("inbox"))
            errors.Add(E("composition-parts-missing-inbox", baseline + ".persistence", "a composition with parts needs persistence.inbox so received events are recorded before the composite is written."));
    }

    private static List<string>? Cycle(SortedDictionary<string, SortedSet<string>> edges)
    {
        var state = new Dictionary<string, int>(StringComparer.Ordinal);
        var stack = new List<string>();
        foreach (var start in edges.Keys.ToList())
            if (!state.ContainsKey(start) && Visit(start, edges, state, stack) is { } found) return found;
        return null;
    }

    private static List<string>? Visit(string node, SortedDictionary<string, SortedSet<string>> edges, Dictionary<string, int> state, List<string> stack)
    {
        state[node] = 1;
        stack.Add(node);
        IEnumerable<string> next = edges.TryGetValue(node, out var targets) ? targets : Array.Empty<string>();
        foreach (var target in next)
        {
            if (state.GetValueOrDefault(target) == 1)
            {
                var found = stack.Skip(stack.IndexOf(target)).ToList();
                found.Add(target);
                return found;
            }
            if (!state.ContainsKey(target) && Visit(target, edges, state, stack) is { } nested) return nested;
        }
        stack.RemoveAt(stack.Count - 1);
        state[node] = 2;
        return null;
    }

    private static string Ident(Dictionary<string, object?> m) => $"{m.GetValueOrDefault("name")}@{m.GetValueOrDefault("version")}";
    private static string None(string? value) => value ?? "None";
    private static string E(string code, string path, string message) => $"[{code}] {path}: {message}";
}
