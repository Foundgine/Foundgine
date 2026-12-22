using System.IO.Compression;
using System.Text.RegularExpressions;

namespace Foundgine.Cli;

/// <summary>Menu option 1. Behaviour follows tools/foundgine_init.py.</summary>
internal static partial class InitCommand
{
    private const string FoundgineVersion = "3.4.10";

    [GeneratedRegex("[A-Za-z0-9]+")]
    private static partial Regex Word();

    [GeneratedRegex("(?<!^)(?=[A-Z])")]
    private static partial Regex Hump();

    private static string Pascal(string text)
    {
        var name = string.Concat(Word().Matches(text).Select(m => char.ToUpperInvariant(m.Value[0]) + m.Value[1..]));
        return name.Length > 0 && char.IsAsciiLetter(name[0]) ? name : "";
    }

    private static string? Language(string? text) => text switch
    {
        "1" or "csharp" => "csharp",
        "2" or "java" => "java",
        "3" or "both" => "both",
        _ => null
    };

    public static int Run(Options options)
    {
        var yes = options.Has("--yes");
        var lang = options.Get("--lang");
        var name = options.Get("--name");
        var spec = options.Get("--from") is { } source ? ReadSpec(source) : null;
        if (spec is not null && spec.TryGetValue("foundgine.yaml", out var declaredBytes))
        {
            var declared = Templates.Yaml(Templates.Utf8.GetString(declaredBytes), "foundgine.yaml");
            var langs = declared.Strings("languages").Order(StringComparer.Ordinal).ToArray();
            lang ??= langs is ["csharp", "java"] ? "both" : langs.Length == 1 ? langs[0] : null;
            name ??= (declared.Get("workspace") as IDictionary<object, object>)?.Get("name")?.ToString();
        }
        if (yes && lang is null) throw new CliException("--lang csharp|java|both is required with --yes");

        var path = Path.TrimEndingDirectorySeparator(Path.GetFullPath(options.Get("--path") ?? (yes ? "." : Options.Ask("Path", "."))));
        lang = Language(lang ?? Options.Ask("Language: [1] C#  [2] Java  [3] Both", "1"))
               ?? throw new CliException("language must be csharp, java or both");
        var pascal = Pascal(name ?? Path.GetFileName(path));
        if (pascal.Length == 0) throw new CliException($"cannot derive a workspace name from '{Path.GetFileName(path)}'; pass --name");
        if (File.Exists(path) || (Directory.Exists(path) && Directory.EnumerateFileSystemEntries(path).Any()))
            throw new CliException($"{path} is not empty; nothing was written");

        var tokens = new Dictionary<string, string>
        {
            ["Name"] = pascal,
            ["name"] = Hump().Replace(pascal, "-").ToLowerInvariant(),
            ["Namespace"] = pascal,
            ["FoundgineVersion"] = FoundgineVersion,
            ["LanguagesYaml"] = string.Join("\n", (lang == "both" ? ["csharp", "java"] : new[] { lang }).Select(l => $"- {l}"))
        };

        // Everything is rendered in memory first, so a bad template or spec writes nothing.
        var files = Templates.Under("workspace").ToDictionary(
            t => t.Path, t => Templates.Utf8.GetBytes(Templates.Fill(t.Text, tokens, t.Path)), StringComparer.Ordinal);
        if (spec is not null)
        {
            foreach (var key in files.Keys.Where(k => k.StartsWith("definitions/", StringComparison.Ordinal)).ToArray()) files.Remove(key);
            foreach (var (key, data) in spec.Where(s => s.Key != "foundgine.yaml")) files[key] = data;
            // The form's opt-in interfaces and systems; name, namespace, version and languages stay the tool's.
            if (spec.TryGetValue("foundgine.yaml", out var specSettings) && FeaturesBlock(Templates.Utf8.GetString(specSettings)) is { } block)
                files["foundgine.yaml"] = Templates.Utf8.GetBytes(WithFeatures(Templates.Utf8.GetString(files["foundgine.yaml"]), block));
        }

        if (options.Has("--dry-run"))
        {
            Console.WriteLine($"dry run: would create {files.Count} files in {path}");
            foreach (var file in files.Keys.Order(StringComparer.Ordinal)) Console.WriteLine("  " + file);
            return 0;
        }
        foreach (var (relative, data) in files)
        {
            var target = Path.Combine(path, relative);
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.WriteAllBytes(target, data);
        }
        Console.WriteLine($"Created workspace '{pascal}' ({lang}) in {path}: {files.Count} files.");

        if (options.Has("--generate") || (!yes && Options.Ask("Generate projects from the YAML now? (y/n)", "y").StartsWith('y')))
            return GenerateCommand.Run(new Options(["--path", path, "--yes"], ["--path"], ["--yes"]));
        Console.WriteLine("Next: run 'foundgine generate' to generate projects from the YAML.");
        return 0;
    }

    /// <summary>The `features:` block as text (header and every following indented or blank line); same rule as tools/foundgine_init.py.</summary>
    private static string? FeaturesBlock(string text)
    {
        var lines = text.ReplaceLineEndings("\n").Split('\n');
        var start = Array.IndexOf(lines, "features:");
        if (start < 0) return null;
        var end = start + 1;
        while (end < lines.Length && (lines[end].Length == 0 || lines[end][0] is ' ' or '\t')) end++;
        return string.Join('\n', lines[start..end]).TrimEnd('\n') + "\n";
    }

    private static string WithFeatures(string settings, string block)
    {
        var old = FeaturesBlock(settings);
        if (old is null) return settings.TrimEnd('\n') + "\n" + block;
        var at = settings.IndexOf(old, StringComparison.Ordinal);
        return settings[..at] + block + settings[(at + old.Length)..];
    }

    /// <summary>Takes only foundgine.yaml and definitions/**.yaml from a folder or zip; no path may leave the workspace.</summary>
    private static Dictionary<string, byte[]> ReadSpec(string source)
    {
        var wanted = new Dictionary<string, byte[]>(StringComparer.Ordinal);

        void Take(string relative, Func<Stream> open)
        {
            if (relative.Contains('\\') || relative.Contains(':') || relative.Split('/').Any(p => p is "" or "." or ".."))
                throw new CliException($"unsafe path in {source}: {relative}");
            if (relative != "foundgine.yaml" && !(relative.StartsWith("definitions/", StringComparison.Ordinal)
                    && (relative.EndsWith(".yaml", StringComparison.Ordinal) || relative.EndsWith(".yml", StringComparison.Ordinal))))
                return;
            using var input = open();
            using var buffer = new MemoryStream();
            input.CopyTo(buffer);
            wanted[relative] = buffer.ToArray();
        }

        if (Directory.Exists(source))
        {
            foreach (var file in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
                Take(Path.GetRelativePath(source, file).Replace(Path.DirectorySeparatorChar, '/'), () => File.OpenRead(file));
        }
        else if (File.Exists(source))
        {
            using var zip = ZipFile.OpenRead(source);
            foreach (var entry in zip.Entries.Where(e => !e.FullName.EndsWith('/'))) Take(entry.FullName, entry.Open);
        }
        else throw new CliException($"{source} is not a folder or a .zip");

        return wanted.ContainsKey("definitions/foundgine.root.yaml")
            ? wanted
            : throw new CliException($"{source} has no definitions/foundgine.root.yaml");
    }
}
