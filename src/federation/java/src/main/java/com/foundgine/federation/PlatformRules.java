package com.foundgine.federation;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The declarative model platform rules the federation enforces, ported rule for rule from platform_errors in
 * tools/yaml-pipeline/yaml_contract.py (everything except the db-integration rules, which apply to `integrations:` the federation
 * does not declare): model type and ownership, property references, service persistence and ownership, topics, subscriptions,
 * inbox-gated composition with parts, cache keys, composite models and the composition cycle check. Rule order, reason codes,
 * paths and message text match the Python reference over the merged document (domain models in registration order, then the
 * `models:` of services.yaml), so the output lines are comparable byte for byte. Active when enterprise.yaml declares a
 * `services` file. The YAML reader keeps scalars as strings, so booleans are the strings "true" and "false".
 */
final class PlatformRules {
    private PlatformRules() {}

    private static final Set<String> CACHE_PLACEHOLDERS = new TreeSet<>(Set.of("service", "model", "id"));
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)\\}");

    static List<String> check(Path root, Map<String, Object> enterprise, List<Map<String, Object>> domainRefs) {
        var errors = new ArrayList<String>();
        if (enterprise.get("services") == null) return errors;
        var servicesDoc = Definitions.map(Definitions.read(root.resolve(Definitions.req(enterprise, "services"))), "services");
        var modelList = new ArrayList<Map<String, Object>>();
        for (var ref : domainRefs) {
            var modelDoc = Definitions.map(Definitions.read(root.resolve(Definitions.req(ref, "path")).resolve("model.yaml")), "model.yaml");
            modelList.addAll(Definitions.maps(modelDoc.get("models"), "models"));
        }
        modelList.addAll(Definitions.maps(servicesDoc.get("models"), "models"));
        var models = new LinkedHashMap<String, Map<String, Object>>();
        for (var m : modelList) models.put(ident(m), m);

        var assetIds = new HashSet<String>();
        for (var a : Definitions.maps(servicesDoc.get("assets"), "assets")) assetIds.add(Definitions.req(a, "id"));
        var services = Definitions.maps(servicesDoc.get("services"), "services");
        var platform = new LinkedHashMap<String, Map<String, Object>>();
        for (var s : services) platform.put(Definitions.req(s, "id"), s);

        var seen = new HashSet<String>();
        for (int i = 0; i < services.size(); i++) {
            var id = Definitions.req(services.get(i), "id");
            if (!seen.add(id)) errors.add(e("duplicate-service-id", "$.services[" + i + "].id", "service id '" + id + "' is declared more than once."));
        }

        var ownerOf = new LinkedHashMap<String, String>();
        for (int i = 0; i < modelList.size(); i++) {
            var m = modelList.get(i);
            var ident = ident(m);
            if (!m.containsKey("type")) errors.add(e("model-missing-type", "$.models[" + i + "]", "model '" + ident + "' must declare type: atomic | composite."));
            var ownership = m.get("ownership");
            if (ownership == null) errors.add(e("model-missing-ownership", "$.models[" + i + "]", "model '" + ident + "' must declare ownership.service."));
            else {
                var service = Definitions.req(Definitions.map(ownership, "ownership"), "service");
                ownerOf.put(ident, service);
                if (!platform.containsKey(service))
                    errors.add(e("ownership-unknown-service", "$.models[" + i + "].ownership.service", "model '" + ident + "' is owned by unknown service '" + service + "'."));
            }
            var props = Definitions.maps(m.get("properties"), "properties");
            for (int j = 0; j < props.size(); j++) {
                var references = props.get(j).get("references");
                if (references instanceof String r && !r.isEmpty() && !models.containsKey(r))
                    errors.add(e("reference-unknown-model", "$.models[" + i + "].properties[" + j + "].references", "references unknown model '" + r + "'."));
            }
        }

        var assetUsers = new HashMap<String, String>();
        var dbContexts = new HashMap<String, String>();
        for (int i = 0; i < services.size(); i++) {
            var s = services.get(i);
            var sid = Definitions.req(s, "id");
            var base = "$.services[" + i + "]";
            var persistence = Definitions.map(s.get("persistence"), "service '" + sid + "' persistence");
            var asset = Definitions.req(persistence, "asset");
            if (!assetIds.contains(asset)) errors.add(e("unknown-persistence-asset", base + ".persistence.asset", "service '" + sid + "' references unknown asset '" + asset + "'."));
            else if (assetUsers.containsKey(asset))
                errors.add(e("shared-persistence-asset", base + ".persistence.asset", "asset '" + asset + "' is already the persistence of service '" + assetUsers.get(asset) + "'; services never share a database."));
            else assetUsers.put(asset, sid);
            var context = Definitions.req(persistence, "dbContext");
            if (dbContexts.containsKey(context))
                errors.add(e("duplicate-dbcontext", base + ".persistence.dbContext", "DbContext '" + context + "' is already used by service '" + dbContexts.get(context) + "'."));
            dbContexts.putIfAbsent(context, sid);

            var owns = Definitions.strings(s.get("owns"));
            for (int j = 0; j < owns.size(); j++) {
                var ident = owns.get(j);
                if (!models.containsKey(ident)) errors.add(e("owns-unknown-model", base + ".owns[" + j + "]", "service '" + sid + "' owns unknown model '" + ident + "'."));
                else if (!sid.equals(ownerOf.get(ident)))
                    errors.add(e("owns-conflicts-with-ownership", base + ".owns[" + j + "]", "service '" + sid + "' lists '" + ident + "' but the model declares owner '" + none(ownerOf.get(ident)) + "'."));
            }
            for (var entry : ownerOf.entrySet())
                if (entry.getValue().equals(sid) && !owns.contains(entry.getKey()))
                    errors.add(e("owns-missing-model", base + ".owns", "model '" + entry.getKey() + "' declares owner '" + sid + "' but the service does not list it in owns."));

            if (s.get("events") != null) {
                var topic = Definitions.req(Definitions.map(s.get("events"), "events"), "topic");
                if (!topic.equals("foundgine.api." + sid + ".events"))
                    errors.add(e("invalid-topic-name", base + ".events.topic", "must be 'foundgine.api." + sid + ".events'."));
            }
            if (s.containsKey("runtimeTopic") && !("foundgine.api." + sid + ".runtime").equals(s.get("runtimeTopic")))
                errors.add(e("invalid-topic-name", base + ".runtimeTopic", "must be 'foundgine.api." + sid + ".runtime'."));

            var subscriptions = Definitions.maps(s.get("subscriptions"), "subscriptions");
            var subscribed = new HashSet<String>();
            for (int j = 0; j < subscriptions.size(); j++) {
                var sub = subscriptions.get(j);
                var path = base + ".subscriptions[" + j + "]";
                var model = Definitions.req(sub, "model");
                var from = Definitions.req(sub, "from");
                if (subscribed.contains(model)) errors.add(e("duplicate-subscription", path + ".model", "model '" + model + "' is subscribed more than once."));
                subscribed.add(model);
                if (!models.containsKey(model)) errors.add(e("subscription-unknown-model", path + ".model", "unknown model '" + model + "'."));
                if (!platform.containsKey(from)) errors.add(e("subscription-unknown-service", path + ".from", "unknown service '" + from + "'."));
                else if (from.equals(sid)) errors.add(e("subscription-from-self", path + ".from", "a service cannot subscribe to its own events."));
                else if (models.containsKey(model) && !from.equals(ownerOf.get(model)))
                    errors.add(e("subscription-source-not-owner", path + ".from", "service '" + from + "' does not own '" + model + "' (owner: '" + none(ownerOf.get(model)) + "')."));
            }

            if (s.get("composition") != null) composition(errors, s, sid, base, persistence, subscriptions, models, ownerOf);

            if (s.get("cache") != null) {
                var key = Definitions.req(Definitions.map(s.get("cache"), "cache"), "key");
                var placeholders = new TreeSet<String>();
                var matcher = PLACEHOLDER.matcher(key);
                while (matcher.find()) placeholders.add(matcher.group(1));
                for (var unknown : placeholders)
                    if (!CACHE_PLACEHOLDERS.contains(unknown))
                        errors.add(e("cache-key-unknown-placeholder", base + ".cache.key", "unknown placeholder '{" + unknown + "}'; allowed: ['id', 'model', 'service']."));
                if (!placeholders.contains("id")) errors.add(e("cache-key-missing-id", base + ".cache.key", "the key must contain {id}."));
            }
        }

        for (int i = 0; i < modelList.size(); i++) {
            var m = modelList.get(i);
            var ident = ident(m);
            if ("composite".equals(m.get("type"))) {
                var owner = platform.get(ownerOf.getOrDefault(ident, ""));
                if (owner != null) {
                    var composition = owner.get("composition") == null ? Map.<String, Object>of() : Definitions.map(owner.get("composition"), "composition");
                    if (!ident.equals(composition.get("model")))
                        errors.add(e("composite-model-without-composition", "$.models[" + i + "]", "composite model '" + ident + "' needs a composition block on service '" + Definitions.req(owner, "id") + "'."));
                }
            }
        }

        var edges = new TreeMap<String, Set<String>>();
        for (var s : services) {
            if (s.get("composition") == null) continue;
            var sid = Definitions.req(s, "id");
            for (var sub : Definitions.maps(s.get("subscriptions"), "subscriptions")) {
                var owner = ownerOf.get(Definitions.req(sub, "model"));
                if (owner != null && !owner.equals(sid)) edges.computeIfAbsent(sid, k -> new TreeSet<>()).add(owner);
            }
        }
        var cycle = cycle(edges);
        if (cycle != null) errors.add(e("composite-cycle", "$.services", "composition dependency cycle: " + String.join(" -> ", cycle) + "."));
        return errors;
    }

    private static void composition(List<String> errors, Map<String, Object> s, String sid, String base, Map<String, Object> persistence,
                                    List<Map<String, Object>> subscriptions, Map<String, Map<String, Object>> models, Map<String, String> ownerOf) {
        var composition = Definitions.map(s.get("composition"), "composition");
        var path = base + ".composition";
        var compositionModel = Definitions.req(composition, "model");
        var target = models.get(compositionModel);
        if (target == null || !sid.equals(ownerOf.get(compositionModel)))
            errors.add(e("composition-model-not-owned", path + ".model", "service '" + sid + "' composes '" + compositionModel + "' but does not own it."));
        else if (!"composite".equals(target.get("type")))
            errors.add(e("composition-model-not-composite", path + ".model", "'" + compositionModel + "' must be type: composite."));
        if (subscriptions.isEmpty())
            errors.add(e("composition-without-sources", path, "a composition needs at least one subscription to a model another service owns."));
        var reconciliation = composition.get("reconciliation") == null ? Map.<String, Object>of() : Definitions.map(composition.get("reconciliation"), "reconciliation");
        if ("true".equals(reconciliation.get("enabled")) && !reconciliation.containsKey("interval"))
            errors.add(e("reconciliation-missing-interval", path + ".reconciliation", "an enabled reconciliation requires interval."));

        var parts = Definitions.maps(composition.get("parts"), "parts");
        if (parts.isEmpty()) return;
        var declared = new LinkedHashMap<String, Map<String, Object>>();
        var subscribedModels = new HashSet<String>();
        for (var sub : subscriptions) subscribedModels.add(Definitions.req(sub, "model"));
        for (int k = 0; k < parts.size(); k++) {
            var part = parts.get(k);
            var ppath = path + ".parts[" + k + "]";
            var partModel = Definitions.req(part, "model");
            if (declared.containsKey(partModel)) errors.add(e("duplicate-composition-part", ppath + ".model", "part '" + partModel + "' is declared more than once."));
            declared.putIfAbsent(partModel, part);
            if (!models.containsKey(partModel)) {
                errors.add(e("composition-part-unknown-model", ppath + ".model", "unknown model '" + partModel + "'."));
                continue;
            }
            if (!subscribedModels.contains(partModel))
                errors.add(e("composition-part-not-subscribed", ppath + ".model", "part '" + partModel + "' is not among the service's subscriptions."));
            var join = part.get("joinProperty");
            if (join != null && !propertyNames(models.get(partModel)).contains(join))
                errors.add(e("composition-part-unknown-property", ppath + ".joinProperty", "'" + join + "' is not a property of model '" + partModel + "'."));
        }
        for (int k = 0; k < parts.size(); k++) {
            var part = parts.get(k);
            if (part.get("via") == null) continue;
            var via = Definitions.map(part.get("via"), "via");
            var ppath = path + ".parts[" + k + "].via";
            var partModel = Definitions.req(part, "model");
            var viaPart = Definitions.req(via, "part");
            if (viaPart.equals(partModel) || !declared.containsKey(viaPart) || !models.containsKey(viaPart)) {
                errors.add(e("composition-via-unknown-part", ppath + ".part", "via part '" + viaPart + "' must be another declared part."));
                continue;
            }
            var viaProperty = Definitions.req(via, "property");
            Map<String, Object> through = null;
            for (var p : Definitions.maps(models.get(viaPart).get("properties"), "properties"))
                if (viaProperty.equals(p.get("name"))) { through = p; break; }
            if (through == null) errors.add(e("composition-part-unknown-property", ppath + ".property", "'" + viaProperty + "' is not a property of model '" + viaPart + "'."));
            else if (!partModel.equals(through.get("references")))
                errors.add(e("composition-via-not-reference", ppath + ".property", "'" + viaProperty + "' on '" + viaPart + "' does not reference '" + partModel + "'."));
        }
        boolean anyRequired = false;
        for (var part : parts) if (!"false".equals(part.get("required"))) anyRequired = true;
        if (!anyRequired) errors.add(e("composition-no-required-part", path + ".parts", "at least one part must be required, otherwise nothing gates the first insert."));
        if (!persistence.containsKey("inbox"))
            errors.add(e("composition-parts-missing-inbox", base + ".persistence", "a composition with parts needs persistence.inbox so received events are recorded before the composite is written."));
    }

    private static List<String> cycle(Map<String, Set<String>> edges) {
        var state = new HashMap<String, Integer>();
        var stack = new ArrayList<String>();
        for (var start : edges.keySet()) {
            if (state.get(start) == null) {
                var found = visit(start, edges, state, stack);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<String> visit(String node, Map<String, Set<String>> edges, Map<String, Integer> state, List<String> stack) {
        state.put(node, 1);
        stack.add(node);
        for (var target : new TreeSet<>(edges.getOrDefault(node, Set.of()))) {
            if (Integer.valueOf(1).equals(state.get(target))) {
                var found = new ArrayList<>(stack.subList(stack.indexOf(target), stack.size()));
                found.add(target);
                return found;
            }
            if (state.get(target) == null) {
                var found = visit(target, edges, state, stack);
                if (found != null) return found;
            }
        }
        stack.remove(stack.size() - 1);
        state.put(node, 2);
        return null;
    }

    private static Set<Object> propertyNames(Map<String, Object> model) {
        var names = new LinkedHashSet<Object>();
        for (var p : Definitions.maps(model.get("properties"), "properties")) names.add(p.get("name"));
        return names;
    }

    private static String ident(Map<String, Object> m) { return m.get("name") + "@" + m.get("version"); }
    private static String none(String value) { return value == null ? "None" : value; }
    private static String e(String code, String path, String message) { return "[" + code + "] " + path + ": " + message; }
}
