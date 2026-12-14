using System.Security.Cryptography;
using System.Text.Encodings.Web;
using System.Text.Json;

namespace Foundgine.Cli;

/// <summary>Menu option 2. Behaviour follows tools/foundgine_generate.py, including the foundgine.lock format.</summary>
internal static class GenerateCommand
{
    private const string LockFile = "foundgine.lock";

    private sealed record Output(string Path, byte[] Data, bool Generated);

    private static string Sha(byte[] data) => Convert.ToHexStringLower(SHA256.HashData(data));

    public static int Run(Options options)
    {
        var yes = options.Has("--yes");
        var root = Path.GetFullPath(options.Get("--path") ?? (yes ? "." : Options.Ask("Path", ".")));
        var outputs = Render(root);

        var lockPath = Path.Combine(root, LockFile);
        var locked = ReadLock(lockPath);
        var plan = new List<(string Verb, Output Output)>();
        foreach (var output in outputs.OrderBy(o => o.Path, StringComparer.Ordinal))
        {
            var target = Path.Combine(root, output.Path);
            string verb;
            if (!File.Exists(target)) verb = "create";
            else if (!output.Generated) verb = "keep";
            else
            {
                var current = Sha(File.ReadAllBytes(target));
                verb = current == Sha(output.Data) ? "unchanged"
                    : locked.GetValueOrDefault(output.Path) == current || options.Has("--force") ? "update"
                    : "edited";
            }
            plan.Add((verb, output));
        }
        int Count(string verb) => plan.Count(p => p.Verb == verb);
        var edited = plan.Where(p => p.Verb == "edited").Select(p => p.Output.Path).ToArray();

        if (options.Has("--dry-run"))
        {
            foreach (var (verb, output) in plan.Where(p => p.Verb is "create" or "update" or "edited"))
                Console.WriteLine($"  {verb,-8} {output.Path}");
            Console.WriteLine($"dry run: {Count("create")} to create, {Count("update")} to update, {Count("unchanged")} unchanged, {Count("keep")} kept, {edited.Length} edited");
            return edited.Length > 0 ? 1 : 0;
        }

        foreach (var (_, output) in plan.Where(p => p.Verb is "create" or "update"))
        {
            var target = Path.Combine(root, output.Path);
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            // Write beside the target, then rename, so an interrupted run never leaves half a file.
            var temporary = target + ".foundgine-tmp";
            File.WriteAllBytes(temporary, output.Data);
            File.Move(temporary, target, overwrite: true);
        }
        foreach (var (_, output) in plan.Where(p => p.Output.Generated && p.Verb is "create" or "update" or "unchanged"))
            locked[output.Path] = Sha(output.Data);
        WriteLock(lockPath, locked);

        Console.WriteLine($"Generated: {Count("create")} created, {Count("update")} updated, {Count("unchanged")} unchanged, {Count("keep")} kept (yours).");
        foreach (var path in edited)
            Console.WriteLine($"EDITED   {path}: you changed this generated file; left alone (use --force to overwrite).");
        return edited.Length > 0 ? 1 : 0;
    }

    private static List<Output> Render(string root)
    {
        var file = Path.Combine(root, "foundgine.yaml");
        if (!File.Exists(file)) throw new CliException($"{file} not found; run option 1 (init) first");
        var config = Templates.Yaml(File.ReadAllText(file), file);
        var languages = config.Strings("languages");
        if (languages.Length == 0 || languages.Any(l => l is not ("csharp" or "java")))
            throw new CliException("foundgine.yaml needs languages: [csharp and/or java]");
        foreach (var language in languages.Where(l => l != "csharp"))
            Console.WriteLine($"note: {language} project generation is not implemented yet (checkpoint 4); skipped.");

        var workspace = config.Get("workspace") as IDictionary<object, object>
                        ?? throw new CliException("foundgine.yaml needs a workspace section");
        string Required(string key) => workspace.Get(key)?.ToString() ?? throw new CliException($"foundgine.yaml needs workspace.{key}");
        var tokens = new Dictionary<string, string>
        {
            ["Name"] = Required("name"),
            ["Namespace"] = Required("namespace"),
            ["FoundgineVersion"] = Required("foundgineVersion")
        };
        // The name becomes part of file paths, so it must not be able to leave the workspace.
        if (tokens["Name"].Any(c => !char.IsAsciiLetterOrDigit(c))) throw new CliException("workspace.name must be letters and digits only");
        Count(root, tokens);

        var outputs = new List<Output>();
        if (!languages.Contains("csharp")) return outputs;
        foreach (var (path, text) in Templates.Under("projects/dotnet"))
        {
            var target = "dotnet/" + path.Replace("__Name__", tokens["Name"], StringComparison.Ordinal);
            if (target.EndsWith(".tmpl", StringComparison.Ordinal)) target = target[..^".tmpl".Length]; // *.csproj.tmpl: see SCAFFOLDER-CHECKPOINT-2.md
            outputs.Add(new Output(target, Templates.Utf8.GetBytes(Templates.Fill(text, tokens, path)), target.Split('/').Contains("Generated")));
        }
        return outputs;
    }

    private static void Count(string root, Dictionary<string, string> tokens)
    {
        var definitions = Path.Combine(root, "definitions");
        IDictionary<object, object> Load(string relative)
        {
            var file = Path.Combine(definitions, relative);
            return File.Exists(file) ? Templates.Yaml(File.ReadAllText(file), file) : throw new CliException($"{file} not found");
        }

        int models = 0, relationships = 0, databases = 0;
        foreach (var include in Load("foundgine.root.yaml").Strings("include"))
        {
            var part = Load(include);
            foreach (var model in part.Maps("models"))
            {
                models++;
                var semantic = model.Get("semantic") as IDictionary<object, object>;
                relationships += (semantic?.Get("relationships") as ICollection<object>)?.Count ?? 0;
            }
            databases += part.Maps("integrations").Count(i => i.Get("kind")?.ToString() == "db");
        }
        tokens["EntityCount"] = $"{models}";
        tokens["RelationshipCount"] = $"{relationships}";
        tokens["DbSourceCount"] = $"{databases}";
    }

    private static SortedDictionary<string, string> ReadLock(string path)
    {
        var entries = new SortedDictionary<string, string>(StringComparer.Ordinal);
        if (!File.Exists(path)) return entries;
        try
        {
            using var document = JsonDocument.Parse(File.ReadAllText(path));
            foreach (var property in document.RootElement.GetProperty("files").EnumerateObject())
                entries[property.Name] = property.Value.GetString() ?? "";
        }
        catch (Exception e) when (e is JsonException or KeyNotFoundException or InvalidOperationException)
        {
            throw new CliException($"{path} is not a valid lock file: {e.Message}");
        }
        return entries;
    }

    private static void WriteLock(string path, SortedDictionary<string, string> entries)
    {
        var json = JsonSerializer.Serialize(
            new Dictionary<string, object> { ["files"] = entries },
            new JsonSerializerOptions { WriteIndented = true, NewLine = "\n", Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping });
        File.WriteAllText(path, json + "\n", Templates.Utf8);
    }
}
