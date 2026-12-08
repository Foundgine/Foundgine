namespace Foundgine.Workflow;

/// <summary>Typed reads of a parsed JSON object; every shape problem is a <see cref="StitchingException"/> with the same text Shape.java gives.</summary>
internal static class JsonShape
{
    public static string Str(IReadOnlyDictionary<string, object?> m, string name) =>
        m.TryGetValue(name, out var v) && v is string s ? s : throw new StitchingException($"Missing string '{name}'.");

    public static string? NullableStr(IReadOnlyDictionary<string, object?> m, string name)
    {
        if (!m.TryGetValue(name, out var v) || v is null) return null;
        return v as string ?? throw new StitchingException($"Missing string '{name}'.");
    }

    public static bool Bool(IReadOnlyDictionary<string, object?> m, string name) =>
        m.TryGetValue(name, out var v) && v is bool b ? b : throw new StitchingException($"Missing boolean '{name}'.");

    public static int Integer(IReadOnlyDictionary<string, object?> m, string name)
    {
        if (m.TryGetValue(name, out var v) && v is decimal d && d == decimal.Truncate(d) && d >= int.MinValue && d <= int.MaxValue)
            return (int)d;
        throw new StitchingException($"Missing integer '{name}'.");
    }

    public static IReadOnlyList<object?> Arr(IReadOnlyDictionary<string, object?> m, string name) =>
        m.TryGetValue(name, out var v) && v is List<object?> l ? l : throw new StitchingException($"Missing list '{name}'.");

    public static IReadOnlyList<object?> Optional(IReadOnlyDictionary<string, object?> m, string name)
    {
        if (!m.TryGetValue(name, out var v) || v is null) return [];
        return v as List<object?> ?? throw new StitchingException($"Missing list '{name}'.");
    }

    public static string[] Strings(IReadOnlyDictionary<string, object?> m, string name, bool required) =>
        (required ? Arr(m, name) : Optional(m, name))
            .Select(x => x as string ?? throw new StitchingException($"List '{name}' holds a non-string.")).ToArray();

    public static IReadOnlyDictionary<string, object?> Obj(object? o, string what) =>
        o as IReadOnlyDictionary<string, object?> ?? throw new StitchingException($"{what} is not an object.");
}
