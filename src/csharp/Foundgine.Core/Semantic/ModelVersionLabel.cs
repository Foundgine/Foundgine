namespace Foundgine.Core.Semantic;

/// <summary>
/// The single rule for model version labels (for example <c>v1</c> or <c>2026-12</c>). Labels select a registered
/// model and are used in lookups, logs and distributed lifecycle keys, so they are restricted to a small ASCII
/// alphabet: that makes case-insensitive comparison identical in every SDK and keeps them safe inside keys and paths.
/// </summary>
/// <remarks>
/// A label is 1 to <see cref="MaxLength"/> characters: ASCII letters, digits, <c>.</c>, <c>_</c> and <c>-</c>, starting
/// with a letter or digit. Leading and trailing spaces (U+0020) are removed; no other whitespace is accepted.
/// </remarks>
public static class ModelVersionLabel
{
    public const int MaxLength = 128;

    public const string RuleDescription =
        "A model version label must be 1 to 128 ASCII characters: letters, digits, '.', '_' and '-', starting with a letter or digit.";

    /// <summary>Returns the normalized label or throws. <c>null</c> throws <see cref="ArgumentNullException"/>.</summary>
    public static string Normalize(string? label, string paramName = "label")
    {
        if (label is null) throw new ArgumentNullException(paramName);
        if (!TryNormalize(label, out var normalized))
            throw new ArgumentException(RuleDescription, paramName);
        return normalized;
    }

    public static bool TryNormalize(string? label, out string normalized)
    {
        normalized = string.Empty;
        if (label is null) return false;
        var value = label.Trim(' ');
        if (value.Length == 0 || value.Length > MaxLength || !IsAsciiLetterOrDigit(value[0])) return false;
        foreach (var c in value)
            if (!IsAsciiLetterOrDigit(c) && c != '.' && c != '_' && c != '-')
                return false;
        normalized = value;
        return true;
    }

    private static bool IsAsciiLetterOrDigit(char c) =>
        c is >= 'a' and <= 'z' or >= 'A' and <= 'Z' or >= '0' and <= '9';
}
