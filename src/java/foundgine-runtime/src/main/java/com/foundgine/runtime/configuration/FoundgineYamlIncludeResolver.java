package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Merges a root YAML file with the files named by its {@code include} list into one document, which is
 * then validated exactly like a single file. Merge order is deterministic: a file's own entries first,
 * then each include in the order written.
 */
final class FoundgineYamlIncludeResolver {
    private static final int MAX_DEPTH = 8;
    private static final int MAX_FILES = 256;
    private static final List<String> LIST_SECTIONS =
            List.of("models", "integrations", "services", "authentication", "workflows", "mappings", "assets");
    private static final String HTTP = "foundgine.http";

    private final Function<String, String> source;
    private final Set<String> visited = new HashSet<>();

    private FoundgineYamlIncludeResolver(Function<String, String> source) {
        this.source = source;
    }

    static JsonNode resolve(String rootPath, Function<String, String> source) {
        if (source == null) throw new IllegalArgumentException("source must not be null");
        requireSafePath(rootPath);
        var resolver = new FoundgineYamlIncludeResolver(source);
        ObjectNode root = resolver.load(rootPath);
        resolver.expand(root, root, rootPath, 0);
        return root;
    }

    private ObjectNode load(String path) {
        if (!visited.add(path.toLowerCase(Locale.ROOT)))
            throw error("File '" + path + "' is included more than once.");
        if (visited.size() > MAX_FILES) throw error("More than " + MAX_FILES + " configuration files.");
        String text = source.apply(path);
        if (text == null) throw error("Configuration file '" + path + "' was not found.");
        if (text.isBlank()) throw error("Configuration file '" + path + "' is empty.");
        try {
            return (ObjectNode) FoundgineYamlConfigurationCompiler.parse(text);
        } catch (FoundgineYamlConfigurationException exception) {
            throw error(path + ": " + exception.getMessage());
        }
    }

    private void expand(ObjectNode target, ObjectNode file, String path, int depth) {
        JsonNode include = file.remove("include");
        if (include == null) return;
        if (!include.isArray()) throw error(path + ": include must be a list of file paths.");
        if (depth >= MAX_DEPTH) throw error(path + ": includes are nested more than " + MAX_DEPTH + " levels.");
        String folder = path.substring(0, path.lastIndexOf('/') + 1);
        for (JsonNode entry : include) {
            if (!entry.isTextual()) throw error(path + ": include entries must be strings.");
            requireSafePath(entry.asText());
            String child = folder + entry.asText();
            ObjectNode fragment = load(child);
            merge(target, fragment, child);
            expand(target, fragment, child, depth + 1);
        }
    }

    private static void merge(ObjectNode target, ObjectNode fragment, String path) {
        var names = new ArrayList<String>();
        fragment.fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            if (name.equals("include")) continue;
            if (LIST_SECTIONS.contains(name)) append(target, name, fragment.get(name), path);
            else if (name.equals("extensions")) mergeExtensions(target, fragment.get(name), path);
            else if (name.equals("authorization")) {
                if (target.has(name)) throw error(path + ": authorization is already declared.");
                target.set(name, fragment.get(name).deepCopy());
            }
            else throw error(path + ": '" + name + "' is only allowed in the root file.");
        }
    }

    private static void append(ObjectNode target, String name, JsonNode items, String path) {
        if (!items.isArray()) throw error(path + ": '" + name + "' must be a list.");
        JsonNode existing = target.get(name);
        if (existing == null) existing = target.putArray(name);
        if (!(existing instanceof ArrayNode array)) throw error("'" + name + "' must be a list.");
        array.addAll((ArrayNode) items);
    }

    private static void mergeExtensions(ObjectNode target, JsonNode extensions, String path) {
        if (!(extensions instanceof ObjectNode source)) throw error(path + ": 'extensions' must be a mapping.");
        JsonNode existing = target.get("extensions");
        if (existing == null) existing = target.putObject("extensions");
        if (!(existing instanceof ObjectNode merged)) throw error("'extensions' must be a mapping.");
        var fields = source.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            JsonNode current = merged.get(field.getKey());
            if (current == null) {
                merged.set(field.getKey(), field.getValue());
                continue;
            }
            // HTTP domains may be spread across files; any other repeated extension is a conflict.
            if (field.getKey().equals(HTTP) && current instanceof ObjectNode http
                    && field.getValue() instanceof ObjectNode more && more.size() == 1 && more.has("domains")) {
                append(http, "domains", more.get("domains"), path);
                continue;
            }
            throw error(path + ": extension '" + field.getKey() + "' is already declared in another file.");
        }
    }

    private static void requireSafePath(String path) {
        boolean safe = path != null && !path.isBlank() && !path.startsWith("/") && !path.contains("\\")
                && !path.contains(":") && (path.endsWith(".yaml") || path.endsWith(".yml"));
        if (safe)
            for (String segment : path.split("/", -1))
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) safe = false;
        if (!safe) throw error("Unsafe or unsupported include path '" + path
                + "'; use a relative .yaml/.yml path with '/' separators and no '.' or '..' segments.");
    }

    private static FoundgineYamlConfigurationException error(String message) {
        return new FoundgineYamlConfigurationException(List.of(message));
    }
}
