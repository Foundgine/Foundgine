namespace Foundgine.Cli;

internal sealed class CliException(string message) : Exception(message);

/// <summary>The few options the two commands take; unknown or incomplete ones are errors.</summary>
internal sealed class Options
{
    private readonly Dictionary<string, string?> _set = new(StringComparer.Ordinal);

    public Options(string[] args, string[] withValue, string[] flags)
    {
        for (var i = 0; i < args.Length; i++)
        {
            var name = args[i];
            if (flags.Contains(name)) _set[name] = null;
            else if (withValue.Contains(name) && i + 1 < args.Length && !args[i + 1].StartsWith("--", StringComparison.Ordinal)) _set[name] = args[++i];
            else throw new CliException(withValue.Contains(name) ? $"{name} needs a value" : $"unknown option '{name}'");
        }
    }

    public bool Has(string flag) => _set.ContainsKey(flag);
    public string? Get(string name) => _set.GetValueOrDefault(name);

    public static string Ask(string prompt, string fallback)
    {
        Console.Write($"{prompt} [{fallback}]: ");
        var answer = Console.ReadLine()?.Trim();
        return string.IsNullOrEmpty(answer) ? fallback : answer;
    }
}
