package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Declarative model platform extension of the v1 contract: model type and ownership, platform services
 * (persistence, owns, events, subscriptions, composition, cache) and the per-column storage facts.
 *
 * <p>Mirrors {@code tools/yaml-pipeline/yaml_contract.py} ({@code platform_errors}) and the JSON schema. Semantic
 * errors read {@code [code] $.yaml.path: message}; the codes are asserted by the shared corpus in
 * {@code src/conformance/configuration/platform}. The semantic rules apply only to a document that declares a platform
 * service (a {@code services[]} entry without {@code kind}) or any model {@code ownership}.
 */
final class FoundgineYamlPlatformValidator {
    private static final Pattern ID = Pattern.compile("^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*$");
    private static final Pattern DB_CONTEXT = Pattern.compile("^[A-Z][A-Za-z0-9]*$");
    private static final Pattern MODEL_REFERENCE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*@[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$");
    private static final Pattern DURATION = Pattern.compile("^[0-9]+(?:\\.[0-9]+)?(?:ms|s|m|h)$");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)}");
    private static final Set<String> CACHE_KEY_PLACEHOLDERS = Set.of("service", "model", "id");

    private FoundgineYamlPlatformValidator() {
    }

    static boolean isPlatformDocument(JsonNode root) {
        for (JsonNode service : root.path("services")) if (!service.has("kind")) return true;
        for (JsonNode model : root.path("models")) if (model.has("ownership")) return true;
        return false;
    }

    /** Allowed fields of a platform service; operation services (with {@code kind}) keep their own list. */
    static final String[] PLATFORM_SERVICE_FIELDS = {
            "id", "persistence", "owns", "events", "runtimeTopic", "subscriptions", "composition", "cache"};

    static void validate(JsonNode root, List<String> errors) {
        int before = errors.size();
        shape(root, errors);
        // Like the schema-then-semantic order of the reference: semantic rules assume a well-formed document.
        if (errors.size() != before || !isPlatformDocument(root)) return;
        semantic(root, errors);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Shape (what the JSON schema enforces)
    // ---------------------------------------------------------------------------------------------------------

    private static void shape(JsonNode root, List<String> errors) {
        JsonNode models = root.path("models");
        if (models.isArray()) {
            for (JsonNode model : models) {
                String owner = "Model '" + text(model, "name") + "'";
                if (model.has("type") && !isOneOf(model.path("type"), "atomic", "composite"))
                    errors.add(owner + " type must be 'atomic' or 'composite'.");
                if (model.has("ownership")) {
                    JsonNode ownership = model.path("ownership");
                    if (!ownership.isObject() || !matches(ownership.path("service"), ID))
                        errors.add(owner + " ownership requires a service id.");
                }
                for (JsonNode property : model.path("properties"))
                    if (property.has("references") && !matches(property.path("references"), MODEL_REFERENCE))
                        errors.add(owner + " property '" + text(property, "name") + "' references must be a 'Name@version' reference.");
            }
        }
        JsonNode services = root.path("services");
        if (services.isArray()) {
            for (JsonNode service : services) if (service.isObject() && !service.has("kind")) platformService(service, errors);
        }
        for (JsonNode integration : root.path("integrations")) {
            JsonNode db = integration.path("db");
            if (!db.isObject()) continue;
            String path = "Integration '" + text(integration, "id") + "' db";
            JsonNode columns = db.path("columns");
            if (columns.isObject()) columns.fields().forEachRemaining(entry -> {
                JsonNode facets = entry.getValue();
                if (!facets.isObject()) return;
                String column = path + ".columns." + entry.getKey();
                if (facets.has("name") && text(facets, "name") == null) errors.add(column + ".name must be a non-empty string.");
                if (facets.has("valueGeneration") && !isOneOf(facets.path("valueGeneration"), "identity", "none"))
                    errors.add(column + ".valueGeneration must be 'identity' or 'none'.");
            });
            if (db.has("identity")) {
                JsonNode identity = db.path("identity");
                if (!identity.isObject() || !isOneOf(identity.path("strategy"), "identity-map"))
                    errors.add(path + ".identity requires strategy 'identity-map'.");
                else if (identity.has("scope") && !isOneOf(identity.path("scope"), "unit-of-work"))
                    errors.add(path + ".identity.scope must be 'unit-of-work'.");
            }
            if (db.has("concurrency")) {
                JsonNode concurrency = db.path("concurrency");
                if (!concurrency.isObject() || text(concurrency, "property") == null)
                    errors.add(path + ".concurrency requires a property.");
                else if (concurrency.has("column") && text(concurrency, "column") == null)
                    errors.add(path + ".concurrency.column must be a non-empty string.");
            }
        }
    }

    private static void platformService(JsonNode service, List<String> errors) {
        String label = "Service '" + text(service, "id") + "'";
        JsonNode persistence = service.path("persistence");
        if (!persistence.isObject()) errors.add(label + " requires persistence with asset and dbContext.");
        else {
            if (!matches(persistence.path("asset"), ID)) errors.add(label + " persistence.asset must be an asset id.");
            if (!matches(persistence.path("dbContext"), DB_CONTEXT)) errors.add(label + " persistence.dbContext must be a type name such as OrderDbContext.");
            if (persistence.has("inbox") && (!persistence.path("inbox").isObject() || text(persistence.path("inbox"), "table") == null))
                errors.add(label + " persistence.inbox requires a table.");
        }
        JsonNode owns = service.path("owns");
        if (!owns.isArray()) errors.add(label + " requires an owns list.");
        else {
            Set<String> seen = new HashSet<>();
            for (JsonNode owned : owns) {
                if (!matches(owned, MODEL_REFERENCE)) errors.add(label + " owns entries must be 'Name@version' references.");
                else if (!seen.add(owned.asText())) errors.add(label + " owns '" + owned.asText() + "' more than once.");
            }
        }
        if (service.has("events")) {
            JsonNode events = service.path("events");
            if (!events.isObject() || text(events, "topic") == null || !isOneOf(events.path("publishing"), "transactional-outbox"))
                errors.add(label + " events requires a topic and publishing 'transactional-outbox'.");
        }
        if (service.has("runtimeTopic") && text(service, "runtimeTopic") == null) errors.add(label + " runtimeTopic must be a non-empty string.");
        if (service.has("subscriptions")) {
            JsonNode subscriptions = service.path("subscriptions");
            if (!subscriptions.isArray()) errors.add(label + " subscriptions must be a list.");
            else for (JsonNode subscription : subscriptions) {
                if (!subscription.isObject() || !matches(subscription.path("model"), MODEL_REFERENCE)
                        || !matches(subscription.path("from"), ID) || !matches(subscription.path("consumerGroup"), ID))
                    errors.add(label + " subscription requires model (Name@version), from and consumerGroup.");
            }
        }
        if (service.has("composition")) {
            JsonNode composition = service.path("composition");
            if (!composition.isObject() || !matches(composition.path("model"), MODEL_REFERENCE)
                    || !isOneOf(composition.path("initialLoad"), "snapshot") || !isOneOf(composition.path("incremental"), "events"))
                errors.add(label + " composition requires model, initialLoad 'snapshot' and incremental 'events'.");
            else {
                if (composition.has("deletionPropagation") && !composition.path("deletionPropagation").isBoolean())
                    errors.add(label + " composition.deletionPropagation must be a boolean.");
                if (composition.has("reconciliation")) {
                    JsonNode reconciliation = composition.path("reconciliation");
                    if (!reconciliation.isObject() || !reconciliation.path("enabled").isBoolean())
                        errors.add(label + " composition.reconciliation requires a boolean enabled.");
                    else if (reconciliation.has("interval") && !matches(reconciliation.path("interval"), DURATION))
                        errors.add(label + " composition.reconciliation.interval must be a duration such as 15m.");
                }
                if (composition.has("completeness")) {
                    JsonNode completeness = composition.path("completeness");
                    if (!completeness.isObject() || !matches(completeness.path("timeout"), DURATION)
                            || !isOneOf(completeness.path("onTimeout"), "mark-incomplete", "discard"))
                        errors.add(label + " composition.completeness requires a timeout duration and onTimeout mark-incomplete|discard.");
                }
                if (composition.has("parts")) {
                    JsonNode parts = composition.path("parts");
                    if (!parts.isArray() || parts.isEmpty()) errors.add(label + " composition.parts must be a non-empty list.");
                    else for (JsonNode part : parts) compositionPartShape(label, part, errors);
                    if (!composition.has("completeness")) errors.add(label + " composition.parts requires composition.completeness.");
                }
            }
        }
        if (service.has("cache")) {
            JsonNode cache = service.path("cache");
            if (!cache.isObject() || !isOneOf(cache.path("provider"), "redis")
                    || !isOneOf(cache.path("strategy"), "refresh-after-commit", "invalidate-after-commit") || text(cache, "key") == null)
                errors.add(label + " cache requires provider 'redis', strategy refresh-after-commit|invalidate-after-commit and a key.");
        }
    }

    private static void compositionPartShape(String label, JsonNode part, List<String> errors) {
        if (!part.isObject() || !matches(part.path("model"), MODEL_REFERENCE)) {
            errors.add(label + " composition part requires model (Name@version).");
            return;
        }
        if (part.has("required") && !part.path("required").isBoolean())
            errors.add(label + " composition part '" + part.path("model").asText() + "' required must be a boolean.");
        boolean join = part.has("joinProperty");
        boolean via = part.has("via");
        if (join == via) {
            errors.add(label + " composition part '" + part.path("model").asText() + "' requires exactly one of joinProperty and via.");
            return;
        }
        if (join && text(part, "joinProperty") == null)
            errors.add(label + " composition part '" + part.path("model").asText() + "' joinProperty must be a non-empty string.");
        if (via && (!part.path("via").isObject() || !matches(part.path("via").path("part"), MODEL_REFERENCE) || text(part.path("via"), "property") == null))
            errors.add(label + " composition part '" + part.path("model").asText() + "' via requires part (Name@version) and property.");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Semantics (platform_errors)
    // ---------------------------------------------------------------------------------------------------------

    private static String err(String code, String path, String message) {
        return "[" + code + "] " + path + ": " + message;
    }

    private static String identity(JsonNode model) {
        return text(model, "name") + "@" + text(model, "version");
    }

    private static void semantic(JsonNode root, List<String> errors) {
        Map<String, JsonNode> models = new LinkedHashMap<>();
        for (JsonNode model : root.path("models")) models.put(identity(model), model);
        Set<String> assetIds = new HashSet<>();
        for (JsonNode asset : root.path("assets")) assetIds.add(text(asset, "id"));

        // Platform services in declaration order, and the ids of operation services (those with kind).
        Map<String, Integer> platformIndex = new LinkedHashMap<>();
        Map<String, JsonNode> platform = new LinkedHashMap<>();
        Set<String> operationIds = new HashSet<>();
        List<JsonNode> serviceList = new ArrayList<>();
        root.path("services").forEach(serviceList::add);
        for (int i = 0; i < serviceList.size(); i++) {
            JsonNode service = serviceList.get(i);
            if (service.has("kind")) operationIds.add(text(service, "id"));
            else {
                platformIndex.put(text(service, "id"), i);
                platform.put(text(service, "id"), service);
            }
        }

        Set<String> seenServiceIds = new HashSet<>();
        for (int i = 0; i < serviceList.size(); i++) {
            JsonNode service = serviceList.get(i);
            if (service.has("kind")) continue;
            String id = text(service, "id");
            if (seenServiceIds.contains(id) || operationIds.contains(id))
                errors.add(err("duplicate-service-id", "$.services[" + i + "].id", "service id '" + id + "' is declared more than once."));
            seenServiceIds.add(id);
        }

        // Models: type, ownership, references.
        Map<String, String> ownerOf = new LinkedHashMap<>();
        List<JsonNode> modelList = new ArrayList<>();
        root.path("models").forEach(modelList::add);
        for (int i = 0; i < modelList.size(); i++) {
            JsonNode model = modelList.get(i);
            String ident = identity(model);
            if (!model.has("type"))
                errors.add(err("model-missing-type", "$.models[" + i + "]", "model '" + ident + "' must declare type: atomic | composite."));
            JsonNode ownership = model.path("ownership");
            if (!model.has("ownership"))
                errors.add(err("model-missing-ownership", "$.models[" + i + "]", "model '" + ident + "' must declare ownership.service."));
            else {
                String owner = text(ownership, "service");
                ownerOf.put(ident, owner);
                if (!platform.containsKey(owner))
                    errors.add(err("ownership-unknown-service", "$.models[" + i + "].ownership.service", "model '" + ident + "' is owned by unknown service '" + owner + "'."));
            }
            JsonNode properties = model.path("properties");
            for (int j = 0; j < properties.size(); j++) {
                String reference = text(properties.get(j), "references");
                if (reference != null && !models.containsKey(reference))
                    errors.add(err("reference-unknown-model", "$.models[" + i + "].properties[" + j + "].references", "references unknown model '" + reference + "'."));
            }
        }

        // Services: persistence, owns, topics, subscriptions, composition, cache.
        Map<String, String> assetUsers = new LinkedHashMap<>();
        Map<String, String> dbContexts = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : platform.entrySet()) {
            String sid = entry.getKey();
            JsonNode service = entry.getValue();
            String base = "$.services[" + platformIndex.get(sid) + "]";
            String asset = text(service.path("persistence"), "asset");
            if (!assetIds.contains(asset))
                errors.add(err("unknown-persistence-asset", base + ".persistence.asset", "service '" + sid + "' references unknown asset '" + asset + "'."));
            else if (assetUsers.containsKey(asset))
                errors.add(err("shared-persistence-asset", base + ".persistence.asset", "asset '" + asset + "' is already the persistence of service '" + assetUsers.get(asset) + "'; services never share a database."));
            else assetUsers.put(asset, sid);
            String context = text(service.path("persistence"), "dbContext");
            if (dbContexts.containsKey(context))
                errors.add(err("duplicate-dbcontext", base + ".persistence.dbContext", "DbContext '" + context + "' is already used by service '" + dbContexts.get(context) + "'."));
            dbContexts.putIfAbsent(context, sid);

            JsonNode owns = service.path("owns");
            Set<String> ownsSet = new HashSet<>();
            for (int j = 0; j < owns.size(); j++) {
                String ident = owns.get(j).asText();
                ownsSet.add(ident);
                if (!models.containsKey(ident))
                    errors.add(err("owns-unknown-model", base + ".owns[" + j + "]", "service '" + sid + "' owns unknown model '" + ident + "'."));
                else if (!sid.equals(ownerOf.get(ident)))
                    errors.add(err("owns-conflicts-with-ownership", base + ".owns[" + j + "]", "service '" + sid + "' lists '" + ident + "' but the model declares owner '" + pyNone(ownerOf.get(ident)) + "'."));
            }
            for (Map.Entry<String, String> owner : ownerOf.entrySet())
                if (sid.equals(owner.getValue()) && !ownsSet.contains(owner.getKey()))
                    errors.add(err("owns-missing-model", base + ".owns", "model '" + owner.getKey() + "' declares owner '" + sid + "' but the service does not list it in owns."));

            if (service.has("events") && !text(service.path("events"), "topic").equals("foundgine.api." + sid + ".events"))
                errors.add(err("invalid-topic-name", base + ".events.topic", "must be 'foundgine.api." + sid + ".events'."));
            if (service.has("runtimeTopic") && !text(service, "runtimeTopic").equals("foundgine.api." + sid + ".runtime"))
                errors.add(err("invalid-topic-name", base + ".runtimeTopic", "must be 'foundgine.api." + sid + ".runtime'."));

            Set<String> subscribed = new HashSet<>();
            JsonNode subscriptions = service.path("subscriptions");
            for (int j = 0; j < subscriptions.size(); j++) {
                JsonNode sub = subscriptions.get(j);
                String path = base + ".subscriptions[" + j + "]";
                String model = text(sub, "model");
                String from = text(sub, "from");
                if (!subscribed.add(model))
                    errors.add(err("duplicate-subscription", path + ".model", "model '" + model + "' is subscribed more than once."));
                if (!models.containsKey(model))
                    errors.add(err("subscription-unknown-model", path + ".model", "unknown model '" + model + "'."));
                if (!platform.containsKey(from))
                    errors.add(err("subscription-unknown-service", path + ".from", "unknown service '" + from + "'."));
                else if (from.equals(sid))
                    errors.add(err("subscription-from-self", path + ".from", "a service cannot subscribe to its own events."));
                else if (models.containsKey(model) && !from.equals(ownerOf.get(model)))
                    errors.add(err("subscription-source-not-owner", path + ".from", "service '" + from + "' does not own '" + model + "' (owner: '" + pyNone(ownerOf.get(model)) + "')."));
            }

            JsonNode composition = service.path("composition");
            if (service.has("composition")) {
                String path = base + ".composition";
                String target = text(composition, "model");
                JsonNode targetModel = models.get(target);
                if (targetModel == null || !sid.equals(ownerOf.get(target)))
                    errors.add(err("composition-model-not-owned", path + ".model", "service '" + sid + "' composes '" + target + "' but does not own it."));
                else if (!"composite".equals(text(targetModel, "type")))
                    errors.add(err("composition-model-not-composite", path + ".model", "'" + target + "' must be type: composite."));
                if (subscriptions.size() == 0)
                    errors.add(err("composition-without-sources", path, "a composition needs at least one subscription to a model another service owns."));
                JsonNode reconciliation = composition.path("reconciliation");
                if (reconciliation.path("enabled").asBoolean(false) && !reconciliation.has("interval"))
                    errors.add(err("reconciliation-missing-interval", path + ".reconciliation", "an enabled reconciliation requires interval."));
                compositionParts(composition, path, base, service, models, errors);
            }

            if (service.has("cache")) {
                Set<String> placeholders = new TreeSet<>();
                Matcher matcher = PLACEHOLDER.matcher(text(service.path("cache"), "key"));
                while (matcher.find()) placeholders.add(matcher.group(1));
                for (String unknown : placeholders)
                    if (!CACHE_KEY_PLACEHOLDERS.contains(unknown))
                        errors.add(err("cache-key-unknown-placeholder", base + ".cache.key", "unknown placeholder '{" + unknown + "}'; allowed: [" + "'id', 'model', 'service'" + "]."));
                if (!placeholders.contains("id"))
                    errors.add(err("cache-key-missing-id", base + ".cache.key", "the key must contain {id}."));
            }
        }

        // Every composite model is composed by exactly its owning service.
        for (int i = 0; i < modelList.size(); i++) {
            JsonNode model = modelList.get(i);
            String ident = identity(model);
            if (!"composite".equals(text(model, "type"))) continue;
            JsonNode owner = platform.get(ownerOf.get(ident));
            if (owner != null && !ident.equals(text(owner.path("composition"), "model")))
                errors.add(err("composite-model-without-composition", "$.models[" + i + "]", "composite model '" + ident + "' needs a composition block on service '" + text(owner, "id") + "'."));
        }

        // Composition dependencies between services must be acyclic.
        Map<String, Set<String>> edges = new TreeMap<>();
        for (JsonNode service : platform.values()) {
            if (!service.has("composition")) continue;
            for (JsonNode sub : service.path("subscriptions")) {
                String owner = ownerOf.get(text(sub, "model"));
                if (owner != null && !owner.equals(text(service, "id")))
                    edges.computeIfAbsent(text(service, "id"), k -> new TreeSet<>()).add(owner);
            }
        }
        List<String> cycle = compositionCycle(edges);
        if (cycle != null) errors.add(err("composite-cycle", "$.services", "composition dependency cycle: " + String.join(" -> ", cycle) + "."));

        // Db integrations: the owning service's asset and storage facts against model properties.
        JsonNode integrations = root.path("integrations");
        for (int i = 0; i < integrations.size(); i++) {
            JsonNode integration = integrations.get(i);
            String ident = text(integration, "model");
            if (!"db".equals(text(integration, "kind")) || !models.containsKey(ident)) continue;
            JsonNode db = integration.path("db");
            String base = "$.integrations[" + i + "].db";
            JsonNode owner = platform.get(ownerOf.get(ident));
            if (owner != null && !text(db, "connectionRef").equals(text(owner.path("persistence"), "asset")))
                errors.add(err("integration-asset-differs-from-owner", base + ".connectionRef", "model '" + ident + "' is owned by '" + text(owner, "id") + "' whose persistence asset is '" + text(owner.path("persistence"), "asset") + "', not '" + text(db, "connectionRef") + "'."));
            Set<String> properties = new HashSet<>();
            for (JsonNode property : models.get(ident).path("properties")) properties.add(text(property, "name"));

            propertyList(base + ".key", db.path("key"), properties, ident, errors);
            JsonNode columns = db.path("columns");
            if (columns.isObject()) columns.fieldNames().forEachRemaining(column -> {
                if (!properties.contains(column))
                    errors.add(err("storage-unknown-property", base + ".columns." + column, "'" + column + "' is not a property of model '" + ident + "'."));
            });
            JsonNode indexes = db.path("indexes");
            for (int k = 0; k < indexes.size(); k++)
                propertyList(base + ".indexes[" + k + "].properties", indexes.get(k).path("properties"), properties, ident, errors);
            JsonNode foreignKeys = db.path("foreignKeys");
            for (int k = 0; k < foreignKeys.size(); k++)
                propertyList(base + ".foreignKeys[" + k + "].properties", foreignKeys.get(k).path("properties"), properties, ident, errors);
            if (columns.isObject()) {
                Map<String, String> physical = new LinkedHashMap<>();
                columns.fields().forEachRemaining(entry -> {
                    String name = text(entry.getValue(), "name");
                    if (name == null) return;
                    if (physical.containsKey(name))
                        errors.add(err("duplicate-column-name", base + ".columns." + entry.getKey() + ".name", "column name '" + name + "' is already used by '" + physical.get(name) + "'."));
                    physical.putIfAbsent(name, entry.getKey());
                });
            }
        }
    }

    /**
     * Inbox-gated composition: the first insert of a composite waits for every required part, while an existing
     * composite row is updated immediately, so completeness only ever gates insertions.
     */
    private static void compositionParts(JsonNode composition, String path, String base, JsonNode service,
            Map<String, JsonNode> models, List<String> errors) {
        JsonNode parts = composition.path("parts");
        if (!parts.isArray() || parts.isEmpty()) return;
        Map<String, JsonNode> declared = new LinkedHashMap<>();
        Set<String> subscribedModels = new HashSet<>();
        for (JsonNode sub : service.path("subscriptions")) subscribedModels.add(text(sub, "model"));
        for (int k = 0; k < parts.size(); k++) {
            JsonNode part = parts.get(k);
            String ppath = path + ".parts[" + k + "]";
            String partModel = text(part, "model");
            if (declared.containsKey(partModel))
                errors.add(err("duplicate-composition-part", ppath + ".model", "part '" + partModel + "' is declared more than once."));
            declared.putIfAbsent(partModel, part);
            if (!models.containsKey(partModel)) {
                errors.add(err("composition-part-unknown-model", ppath + ".model", "unknown model '" + partModel + "'."));
                continue;
            }
            if (!subscribedModels.contains(partModel))
                errors.add(err("composition-part-not-subscribed", ppath + ".model", "part '" + partModel + "' is not among the service's subscriptions."));
            String join = text(part, "joinProperty");
            if (join != null && findProperty(models.get(partModel), join) == null)
                errors.add(err("composition-part-unknown-property", ppath + ".joinProperty", "'" + join + "' is not a property of model '" + partModel + "'."));
        }
        boolean anyRequired = false;
        for (int k = 0; k < parts.size(); k++) {
            JsonNode part = parts.get(k);
            if (part.path("required").asBoolean(true)) anyRequired = true;
            JsonNode via = part.path("via");
            if (!part.has("via")) continue;
            String ppath = path + ".parts[" + k + "].via";
            String viaPart = text(via, "part");
            if (viaPart.equals(text(part, "model")) || !declared.containsKey(viaPart) || !models.containsKey(viaPart)) {
                errors.add(err("composition-via-unknown-part", ppath + ".part", "via part '" + viaPart + "' must be another declared part."));
                continue;
            }
            JsonNode through = findProperty(models.get(viaPart), text(via, "property"));
            if (through == null)
                errors.add(err("composition-part-unknown-property", ppath + ".property", "'" + text(via, "property") + "' is not a property of model '" + viaPart + "'."));
            else if (!text(part, "model").equals(text(through, "references")))
                errors.add(err("composition-via-not-reference", ppath + ".property", "'" + text(via, "property") + "' on '" + viaPart + "' does not reference '" + text(part, "model") + "'."));
        }
        if (!anyRequired)
            errors.add(err("composition-no-required-part", path + ".parts", "at least one part must be required, otherwise nothing gates the first insert."));
        if (!service.path("persistence").has("inbox"))
            errors.add(err("composition-parts-missing-inbox", base + ".persistence", "a composition with parts needs persistence.inbox so received events are recorded before the composite is written."));
    }

    private static JsonNode findProperty(JsonNode model, String name) {
        for (JsonNode property : model.path("properties")) if (name != null && name.equals(text(property, "name"))) return property;
        return null;
    }

    private static void propertyList(String path, JsonNode names, Set<String> properties, String ident, List<String> errors) {
        for (int k = 0; k < names.size(); k++) {
            String name = names.get(k).asText();
            if (!properties.contains(name))
                errors.add(err("storage-unknown-property", path + "[" + k + "]", "'" + name + "' is not a property of model '" + ident + "'."));
        }
    }

    private static List<String> compositionCycle(Map<String, Set<String>> edges) {
        Map<String, Integer> state = new LinkedHashMap<>();
        List<String> stack = new ArrayList<>();
        for (String start : edges.keySet()) {
            if (state.get(start) != null) continue;
            List<String> found = visit(start, edges, state, stack);
            if (found != null) return found;
        }
        return null;
    }

    private static List<String> visit(String node, Map<String, Set<String>> edges, Map<String, Integer> state, List<String> stack) {
        state.put(node, 1);
        stack.add(node);
        for (String target : edges.getOrDefault(node, Set.of())) {
            Integer targetState = state.get(target);
            if (targetState != null && targetState == 1) {
                List<String> cycle = new ArrayList<>(stack.subList(stack.indexOf(target), stack.size()));
                cycle.add(target);
                return cycle;
            }
            if (targetState == null) {
                List<String> found = visit(target, edges, state, stack);
                if (found != null) return found;
            }
        }
        stack.remove(stack.size() - 1);
        state.put(node, 2);
        return null;
    }

    // ---------------------------------------------------------------------------------------------------------

    private static String pyNone(String value) {
        return value == null ? "None" : value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static boolean matches(JsonNode value, Pattern pattern) {
        return value.isTextual() && pattern.matcher(value.asText()).matches();
    }

    private static boolean isOneOf(JsonNode value, String... allowed) {
        if (!value.isTextual()) return false;
        for (String candidate : allowed) if (candidate.equals(value.asText())) return true;
        return false;
    }
}
