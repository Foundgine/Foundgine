package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Canonical model IR v1: the language-neutral, resolved form of a validated YAML schemaVersion 1 document.
 * Port of {@code codegen/foundgine_aot/canonical_ir.py}; output must be byte-identical to the Python and C#
 * builders (golden files in {@code src/conformance/configuration/ir/}).
 */
public final class FoundgineCanonicalIr {
    public static final String FORMAT = "foundgine.canonical-ir";
    public static final int VERSION = 1;

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Pattern ACRONYM = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern WORD = Pattern.compile("([a-z0-9])([A-Z])");

    private FoundgineCanonicalIr() {}

    /** Builds the canonical IR JSON (without a trailing newline) for a compiled configuration. */
    public static String compile(FoundgineYamlCompilation compilation) {
        return canonicalJson(build(compilation.document(), compilation.fingerprint()));
    }

    public static ObjectNode build(JsonNode document, String sourceFingerprint) {
        if (!document.path("schemaVersion").isInt() || document.path("schemaVersion").intValue() != 1)
            throw new IllegalArgumentException("canonical IR v1 requires schemaVersion 1.");

        Map<String, List<String>> versions = new LinkedHashMap<>();
        for (JsonNode model : document.path("models"))
            versions.computeIfAbsent(model.path("name").asText(), key -> new ArrayList<>()).add(model.path("version").asText());

        Map<String, JsonNode> dbByModel = new LinkedHashMap<>();
        for (JsonNode integration : document.path("integrations"))
            if ("db".equals(integration.path("kind").asText())) dbByModel.put(integration.path("model").asText(), integration.path("db"));

        List<ObjectNode> models = new ArrayList<>();
        for (JsonNode model : document.path("models")) models.add(model(model, versions, dbByModel));

        List<ObjectNode> services = new ArrayList<>();
        for (JsonNode service : document.path("services")) if (!service.has("kind")) services.add(service(service));

        List<JsonNode> assets = new ArrayList<>();
        for (JsonNode asset : document.path("assets")) {
            ObjectNode item = NODES.objectNode();
            copy(item, asset, "id", "kind", "connectionStringRef");
            assets.add(item);
        }

        List<JsonNode> workflows = new ArrayList<>();
        document.path("workflows").forEach(workflows::add);

        List<JsonNode> bindings = new ArrayList<>();
        for (JsonNode integration : document.path("integrations")) {
            if (!"workflow".equals(integration.path("kind").asText())) continue;
            ObjectNode binding = NODES.objectNode();
            binding.set("model", integration.get("model"));
            binding.set("workflow", integration.path("workflow").get("workflowRef"));
            binding.set("taskQueue", value(integration.path("workflow"), "taskQueue"));
            bindings.add(binding);
        }

        ObjectNode ir = NODES.objectNode();
        ir.put("format", FORMAT);
        ir.put("version", VERSION);
        ir.put("sourceFingerprint", sourceFingerprint);
        copy(ir.putObject("domain"), document.path("domain"), "name", "namespace", "version", "description");
        ir.set("assets", sorted(assets, "id"));
        ir.set("models", sorted(models, "id"));
        ir.set("services", sorted(services, "id"));
        ir.set("workflows", sorted(workflows, "id"));
        ir.set("workflowBindings", sorted(bindings, "model"));
        ir.set("authorization", value(document, "authorization"));
        ir.set("federation", value(document.path("extensions"), "foundgine.federation"));
        return ir;
    }

    public static String snakeCase(String name) {
        String result = ACRONYM.matcher(name).replaceAll("$1_$2");
        return WORD.matcher(result).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
    }

    private static ObjectNode model(JsonNode model, Map<String, List<String>> versions, Map<String, JsonNode> dbByModel) {
        String identity = model.path("name").asText() + "@" + model.path("version").asText();
        JsonNode semantic = model.path("semantic");
        ObjectNode storage = dbByModel.containsKey(identity) ? storage(model, dbByModel.get(identity)) : null;

        ObjectNode result = NODES.objectNode();
        result.put("id", identity);
        result.set("name", model.get("name"));
        result.set("version", model.get("version"));
        result.put("type", textOr(model, "type", "atomic"));
        result.set("service", value(model.path("ownership"), "service"));
        result.set("description", value(model, "description"));
        result.set("key", storage != null ? storage.get("key").deepCopy() : defaultKey(model));
        result.set("aliases", distinctSorted(semantic.path("aliases")));
        result.set("aliasWeights", value(semantic, "aliasWeights"));

        ArrayNode properties = result.putArray("properties");
        for (JsonNode property : model.path("properties")) {
            ObjectNode item = properties.addObject();
            item.set("name", property.get("name"));
            item.set("type", property.get("type"));
            item.set("nullable", property.has("nullable") ? property.get("nullable") : NODES.booleanNode(false));
            item.put("semantic", !(property.path("semantic").isBoolean() && !property.path("semantic").booleanValue()));
            item.set("classification", value(property, "classification"));
            item.set("references", value(property, "references"));
            item.set("aliases", distinctSorted(property.path("aliases")));
            item.set("aliasWeights", value(property, "aliasWeights"));
        }

        List<ObjectNode> relationships = new ArrayList<>();
        for (JsonNode relationship : semantic.path("relationships")) {
            ObjectNode item = NODES.objectNode();
            item.set("name", relationship.get("name"));
            item.put("target", resolve(relationship.path("target").asText(), model.path("version").asText(), versions));
            item.put("cardinality", "many".equalsIgnoreCase(relationship.path("cardinality").asText()) ? "many" : "one");
            item.set("sourceProperty", value(relationship, "sourceProperty"));
            item.set("targetProperty", value(relationship, "targetProperty"));
            item.set("aliases", distinctSorted(relationship.path("aliases")));
            relationships.add(item);
        }
        result.set("relationships", sorted(relationships, "name"));

        List<ObjectNode> operations = new ArrayList<>();
        for (JsonNode operation : model.path("operations")) {
            ObjectNode item = NODES.objectNode();
            item.set("id", operation.get("id"));
            item.set("type", value(operation, "type"));
            operations.add(item);
        }
        result.set("operations", sorted(operations, "id"));
        result.set("storage", storage != null ? storage : NullNode.getInstance());
        return result;
    }

    private static ArrayNode defaultKey(JsonNode model) {
        ArrayNode key = NODES.arrayNode();
        for (JsonNode property : model.path("properties"))
            if ("identifier".equals(property.path("classification").asText())) key.add(property.path("name").asText());
        if (key.isEmpty())
            for (JsonNode property : model.path("properties"))
                if ("Id".equals(property.path("name").asText())) { key.add("Id"); break; }
        return key;
    }

    private static ObjectNode storage(JsonNode model, JsonNode db) {
        ArrayNode key = db.path("key").size() > 0 ? (ArrayNode) db.get("key").deepCopy() : defaultKey(model);
        List<String> keyNames = new ArrayList<>();
        key.forEach(item -> keyNames.add(item.asText()));

        ObjectNode result = NODES.objectNode();
        result.set("connectionRef", db.get("connectionRef"));
        result.put("schema", textOr(db, "schema", "public"));
        result.set("table", db.get("table"));
        result.set("key", key);

        ArrayNode columns = result.putArray("columns");
        for (JsonNode property : model.path("properties")) {
            String name = property.path("name").asText();
            JsonNode facets = db.path("columns").path(name);
            JsonNode mapped = db.path("propertyMappings").path(name);
            if (mapped.isObject()) mapped = mapped.path("column");
            String column = textOr(facets, "name", mapped.isTextual() && !mapped.asText().isEmpty() ? mapped.asText() : snakeCase(name));
            ObjectNode item = columns.addObject();
            item.put("property", name);
            item.put("column", column);
            item.set("required", facets.has("required") ? facets.get("required") : NODES.booleanNode(keyNames.contains(name)));
            for (String facet : List.of("maxLength", "precision", "scale", "valueGeneration")) item.set(facet, value(facets, facet));
        }

        List<ObjectNode> indexes = new ArrayList<>();
        for (JsonNode index : db.path("indexes")) {
            ObjectNode item = NODES.objectNode();
            item.set("name", index.get("name"));
            item.set("properties", index.get("properties"));
            item.set("unique", index.has("unique") ? index.get("unique") : NODES.booleanNode(false));
            indexes.add(item);
        }
        result.set("indexes", sorted(indexes, "name"));

        List<ObjectNode> foreignKeys = new ArrayList<>();
        for (JsonNode foreignKey : db.path("foreignKeys")) {
            ObjectNode item = NODES.objectNode();
            item.set("name", foreignKey.get("name"));
            item.set("properties", foreignKey.get("properties"));
            item.set("references", foreignKey.get("references"));
            item.set("onDelete", foreignKey.has("onDelete") ? foreignKey.get("onDelete") : NODES.textNode("restrict"));
            foreignKeys.add(item);
        }
        result.set("foreignKeys", sorted(foreignKeys, "name"));
        return result;
    }

    private static ObjectNode service(JsonNode service) {
        JsonNode persistence = service.path("persistence");
        ObjectNode result = NODES.objectNode();
        result.set("id", service.get("id"));
        result.set("asset", persistence.get("asset"));
        result.set("dbContext", persistence.get("dbContext"));
        result.set("inbox", value(persistence.path("inbox"), "table"));
        List<String> owns = new ArrayList<>();
        service.path("owns").forEach(item -> owns.add(item.asText()));
        owns.sort(Comparator.naturalOrder());
        ArrayNode ownsNode = result.putArray("owns");
        owns.forEach(ownsNode::add);
        result.set("eventsTopic", value(service.path("events"), "topic"));
        List<ObjectNode> subscriptions = new ArrayList<>();
        for (JsonNode subscription : service.path("subscriptions")) {
            ObjectNode item = NODES.objectNode();
            item.set("model", subscription.get("model"));
            item.set("from", subscription.get("from"));
            subscriptions.add(item);
        }
        subscriptions.sort(Comparator.<ObjectNode, String>comparing(x -> x.path("model").asText())
                .thenComparing(x -> x.path("from").asText()));
        result.putArray("subscriptions").addAll(subscriptions);
        result.set("composition", value(service, "composition"));
        return result;
    }

    private static String resolve(String target, String sourceVersion, Map<String, List<String>> versions) {
        int at = target.indexOf('@');
        if (at >= 0) {
            if (versions.getOrDefault(target.substring(0, at), List.of()).contains(target.substring(at + 1))) return target;
        } else if (versions.getOrDefault(target, List.of()).contains(sourceVersion)) {
            return target + "@" + sourceVersion;
        } else if (versions.getOrDefault(target, List.of()).size() == 1) {
            return target + "@" + versions.get(target).get(0);
        }
        throw new IllegalArgumentException("relationship target '" + target + "' cannot be resolved to one model version.");
    }

    private static void copy(ObjectNode target, JsonNode source, String... fields) {
        for (String field : fields) target.set(field, value(source, field));
    }

    private static JsonNode value(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null ? NullNode.getInstance() : value.deepCopy();
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isEmpty() ? value.asText() : fallback;
    }

    private static ArrayNode distinctSorted(JsonNode array) {
        TreeSet<String> values = new TreeSet<>();
        array.forEach(item -> values.add(item.asText()));
        ArrayNode result = NODES.arrayNode();
        values.forEach(result::add);
        return result;
    }

    private static <T extends JsonNode> ArrayNode sorted(List<T> items, String key) {
        List<T> copy = new ArrayList<>(items);
        copy.sort(Comparator.comparing(item -> item.path(key).asText()));
        ArrayNode result = NODES.arrayNode();
        copy.forEach(result::add);
        return result;
    }

    /** Compact JSON with ordinally sorted keys and the same string escaping as the Python reference. */
    public static String canonicalJson(JsonNode node) {
        StringBuilder out = new StringBuilder();
        write(node, out);
        return out.toString();
    }

    private static void write(JsonNode node, StringBuilder out) {
        if (node.isObject()) {
            TreeMap<String, JsonNode> fields = new TreeMap<>();
            node.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
            out.append('{');
            String separator = "";
            for (var entry : fields.entrySet()) {
                out.append(separator);
                quote(entry.getKey(), out);
                out.append(':');
                write(entry.getValue(), out);
                separator = ",";
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) out.append(',');
                write(node.get(i), out);
            }
            out.append(']');
        } else if (node.isTextual()) {
            quote(node.asText(), out);
        } else {
            out.append(node.asText("null"));
        }
    }

    private static void quote(String value, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }
}
