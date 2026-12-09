using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json.Nodes;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Merges a root YAML file with the files named by its <c>include</c> list into one document, which is then
/// validated exactly like a single file. Merge order is deterministic: a file's own entries first, then each
/// include in the order written.
/// </summary>
internal static class FoundgineYamlIncludeResolver
{
    private const int MaxDepth = 8;
    private const int MaxFiles = 256;
    private const string Http = "foundgine.http";
    private static readonly string[] ListSections = ["models", "integrations", "services", "authentication", "workflows", "mappings", "assets"];

    public static JsonObject Resolve(string rootPath, Func<string, string?> read)
    {
        ArgumentNullException.ThrowIfNull(read);
        RequireSafePath(rootPath);
        var visited = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var root = Load(rootPath, read, visited);
        Expand(root, root, rootPath, 0, read, visited);
        return root;
    }

    private static JsonObject Load(string path, Func<string, string?> read, HashSet<string> visited)
    {
        if (!visited.Add(path)) throw Error($"File '{path}' is included more than once.");
        if (visited.Count > MaxFiles) throw Error($"More than {MaxFiles} configuration files.");
        var text = read(path) ?? throw Error($"Configuration file '{path}' was not found.");
        if (string.IsNullOrWhiteSpace(text)) throw Error($"Configuration file '{path}' is empty.");
        try { return FoundgineYamlConfigurationCompiler.ParseYaml(text); }
        catch (FoundgineYamlConfigurationException exception) { throw Error($"{path}: {exception.Message}"); }
    }

    private static void Expand(JsonObject target, JsonObject file, string path, int depth,
        Func<string, string?> read, HashSet<string> visited)
    {
        if (!file.TryGetPropertyValue("include", out var include)) return;
        file.Remove("include");
        if (include is not JsonArray entries) throw Error($"{path}: include must be a list of file paths.");
        if (depth >= MaxDepth) throw Error($"{path}: includes are nested more than {MaxDepth} levels.");
        var folder = path[..(path.LastIndexOf('/') + 1)];
        foreach (var entry in entries)
        {
            if (entry is not JsonValue value || !value.TryGetValue<string>(out var relative))
                throw Error($"{path}: include entries must be strings.");
            RequireSafePath(relative);
            var child = folder + relative;
            var fragment = Load(child, read, visited);
            Merge(target, fragment, child);
            Expand(target, fragment, child, depth + 1, read, visited);
        }
    }

    private static void Merge(JsonObject target, JsonObject fragment, string path)
    {
        foreach (var (name, node) in fragment.ToArray())
        {
            if (name == "include") continue;
            if (ListSections.Contains(name)) Append(target, name, node, path);
            else if (name == "extensions") MergeExtensions(target, node, path);
            else if (name == "authorization")
            {
                if (target.ContainsKey(name)) throw Error($"{path}: authorization is already declared.");
                target[name] = node?.DeepClone();
            }
            else throw Error($"{path}: '{name}' is only allowed in the root file.");
        }
    }

    private static void Append(JsonObject target, string name, JsonNode? items, string path)
    {
        if (items is not JsonArray source) throw Error($"{path}: '{name}' must be a list.");
        if (!target.ContainsKey(name)) target[name] = new JsonArray();
        if (target[name] is not JsonArray array) throw Error($"'{name}' must be a list.");
        foreach (var item in source) array.Add(item?.DeepClone());
    }

    private static void MergeExtensions(JsonObject target, JsonNode? extensions, string path)
    {
        if (extensions is not JsonObject source) throw Error($"{path}: 'extensions' must be a mapping.");
        if (!target.ContainsKey("extensions")) target["extensions"] = new JsonObject();
        if (target["extensions"] is not JsonObject merged) throw Error("'extensions' must be a mapping.");
        foreach (var (key, value) in source)
        {
            if (!merged.ContainsKey(key))
            {
                merged[key] = value?.DeepClone();
                continue;
            }
            // HTTP domains may be spread across files; any other repeated extension is a conflict.
            if (key == Http && merged[key] is JsonObject http && value is JsonObject { Count: 1 } more && more.ContainsKey("domains"))
            {
                Append(http, "domains", more["domains"], path);
                continue;
            }
            throw Error($"{path}: extension '{key}' is already declared in another file.");
        }
    }

    private static void RequireSafePath(string? path)
    {
        var safe = !string.IsNullOrWhiteSpace(path) && !path.StartsWith('/') && !path.Contains('\\') && !path.Contains(':')
            && (path.EndsWith(".yaml", StringComparison.Ordinal) || path.EndsWith(".yml", StringComparison.Ordinal))
            && path.Split('/').All(segment => segment is not ("" or "." or ".."));
        if (!safe)
            throw Error($"Unsafe or unsupported include path '{path}'; use a relative .yaml/.yml path with '/' separators and no '.' or '..' segments.");
    }

    private static FoundgineYamlConfigurationException Error(string message) => new([message]);
}
