using System.Text.RegularExpressions;

namespace Foundgine.Federation;

/// <summary>
/// Checks that a requirement says no more and no less than the capability it grounds to, using only the owning domain's
/// published vocabulary. Mirrors the Java <c>Coverage</c> class.
/// </summary>
internal static class FederationCoverage
{
    // Connecting words that narrow nothing.
    private static readonly HashSet<string> Connectors = new(StringComparer.Ordinal) { "across", "within" };

    /// <summary>
    /// True when the phrase is only an alias for two or more records and is part of one of their names: "account" is an
    /// alias of Customer and of BillingAccount. A phrase that is a record's own name ("customer") is not ambiguous.
    /// </summary>
    public static bool IsAmbiguousSubject(string phrase, IEnumerable<FederationDomain> domains)
    {
        var said = FederationLexicon.Normalize(phrase);
        var named = domains.SelectMany(d => d.Models).Where(m => FederationLexicon.Normalize(m.Name) == said
            || m.Aliases.Any(a => FederationLexicon.Normalize(a.Value) == said)).ToArray();
        return named.Length > 1 && named.All(m => FederationLexicon.Normalize(m.Name) != said)
            && named.Any(m => Split(Words(m.Name)).Contains(said));
    }

    /// <summary>The first word of the requirement that the capability's vocabulary never mentions, or null.</summary>
    public static string? UnknownWord(string normalized, FederationDomain domain, FederationCapability capability)
    {
        var model = domain.Model(capability.Model)!;
        var vocabulary = new[] { Words(capability.Name), capability.Description, model.Name, model.Description }
            .Concat(capability.Aliases.Select(a => a.Value)).Concat(capability.IntentExamples)
            .Concat(model.Aliases.Select(a => a.Value)).Concat(model.Properties.Select(p => Words(p.Name)))
            .Concat(capability.Where.SelectMany(p => p.Values.Append(p.Value)))
            .SelectMany(Split).Select(Stem).ToHashSet(StringComparer.Ordinal);
        return Split(normalized).FirstOrDefault(word => !Connectors.Contains(word) && !vocabulary.Contains(Stem(word)));
    }

    /// <summary>
    /// True when the requirement contains no whole capability phrase and is not simply the record's own name: "balance",
    /// "risk" or "purchase order". Only part of it matched, so running the capability would add a condition nobody asked for.
    /// </summary>
    public static bool IsFragment(string text, FederationDomain domain, FederationCapability capability)
    {
        // Stop words stay in the phrase comparison: "at risk" is a whole phrase, "risk" is not.
        var said = RawWords(text).Select(Stem).ToHashSet(StringComparer.Ordinal);
        if (HasWholePhrase(text, capability)) return false;
        // Compared word for word: normalization drops "return" as filler, which would make "product" equal "product return".
        var model = domain.Model(capability.Model)!;
        return !model.Aliases.Select(a => a.Value).Append(model.Name)
            .Any(n => said.SetEquals(RawWords(n).Select(Stem)));
    }

    /// <summary>True when every word of one of the capability's phrases was said.</summary>
    public static bool HasWholePhrase(string text, FederationCapability capability)
    {
        var said = RawWords(text).Select(Stem).ToHashSet(StringComparer.Ordinal);
        return capability.Aliases.Any(a => RawWords(a.Value).Select(Stem).All(said.Contains));
    }

    // "leaving" and "leave", "owing" and "owe" are the same word.
    private static string Stem(string word)
    {
        if (word.Length > 4 && word.EndsWith("ing", StringComparison.Ordinal)) return word[..^3];
        return word.Length > 2 && word.EndsWith('e') ? word[..^1] : word;
    }

    private static IEnumerable<string> Split(string? text) =>
        FederationLexicon.Normalize(text).Split(' ', StringSplitOptions.RemoveEmptyEntries);

    private static IEnumerable<string> RawWords(string text) =>
        Regex.Matches(text.ToLowerInvariant(), "[a-z0-9]+").Select(m => FederationLexicon.Singular(m.Value));

    private static string Words(string identifier) => Regex.Replace(identifier, "(?<=[a-z0-9])(?=[A-Z])", " ");
}
