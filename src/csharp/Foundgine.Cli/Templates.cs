using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using YamlDotNet.Serialization;

namespace Foundgine.Cli;

internal static partial class Templates
{
    public static readonly UTF8Encoding Utf8 = new(encoderShouldEmitUTF8Identifier: false);

    [GeneratedRegex(@"\{\{\w+\}\}")]
    private static partial Regex Token();

    /// <summary>Embedded templates below <paramref name="folder"/>, as ('/'-separated relative path, text).</summary>
    public static IEnumerable<(string Path, string Text)> Under(string folder)
    {
        var assembly = Assembly.GetExecutingAssembly();
        var prefix = $"templates/{folder}/";
        // MSBuild's %(RecursiveDir) uses '\' on Windows.
        foreach (var (name, path) in assembly.GetManifestResourceNames()
                     .Select(n => (n, n.Replace('\\', '/')))
                     .Where(x => x.Item2.StartsWith(prefix, StringComparison.Ordinal))
                     .OrderBy(x => x.Item2, StringComparer.Ordinal))
        {
            using var reader = new StreamReader(assembly.GetManifestResourceStream(name)!, Utf8);
            yield return (path[prefix.Length..], reader.ReadToEnd().ReplaceLineEndings("\n"));
        }
    }

    public static string Fill(string text, IReadOnlyDictionary<string, string> tokens, string file)
    {
        foreach (var (key, value) in tokens) text = text.Replace("{{" + key + "}}", value, StringComparison.Ordinal);
        var left = Token().Match(text);
        return left.Success ? throw new CliException($"unresolved token {left.Value} in {file}") : text;
    }

    public static IDictionary<object, object> Yaml(string text, string file) =>
        new DeserializerBuilder().Build().Deserialize<object>(text) as IDictionary<object, object>
        ?? throw new CliException($"{file} is not a YAML mapping");

    public static object? Get(this IDictionary<object, object> map, string key) => map.TryGetValue(key, out var value) ? value : null;

    public static IEnumerable<IDictionary<object, object>> Maps(this IDictionary<object, object> map, string key) =>
        (map.Get(key) as IEnumerable<object>)?.OfType<IDictionary<object, object>>() ?? [];

    public static string[] Strings(this IDictionary<object, object> map, string key) =>
        (map.Get(key) as IEnumerable<object>)?.Select(x => x?.ToString() ?? "").ToArray() ?? [];
}
