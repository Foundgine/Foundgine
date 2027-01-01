using System.Text.RegularExpressions;

namespace Foundgine.Federation;

/// <summary>
/// Checks that a requirement says no more and no less than the capability it grounds to, using only the owning domain's
/// published vocabulary. Mirrors the Java <c>Coverage</c> class.
/// </summary>
internal static class FederationCoverage
{
    // Nouns that ask for the record itself and narrow nothing.
    private static readonly HashSet<string> RecordNouns = new(StringComparer.Ordinal) { "record", "information", "detail", "data" };

    /// <summary>Drops a leading "records for" / "details of", leaving the record they are about.</summary>
    public static IReadOnlyList<FederationLexicon.Token> WithoutRecordPrefix(IReadOnlyList<FederationLexicon.Token> clause) =>
        clause.Count > 2 && RecordNouns.Contains(FederationLexicon.Singular(clause[0].Lower)) && clause[1].Lower is "for" or "of"
            ? clause.Skip(2).ToArray() : clause;

    /// <summary>True when the clause only says "records" or "details", or repeats the subject's own noun.</summary>
    public static bool AddsNothing(IReadOnlyList<FederationLexicon.Token> clause, string subject)
    {
        var said = FederationLexicon.Normalize(string.Join(" ", clause.Select(t => t.Raw)));
        return said == subject || (said.Length > 0 && said.Split(' ').All(RecordNouns.Contains));
    }

    /// <summary>
    /// The published word one of the first three words most likely meant: one typing slip away ("custmers", "ordres") or
    /// an abbreviation of it ("cust"). Null when every word is published or nothing is close.
    /// </summary>
    public static string? Suggestion(IReadOnlyList<FederationLexicon.Token> clause, IEnumerable<FederationDomain> domains)
    {
        var vocabulary = new SortedSet<string>(StringComparer.Ordinal);
        foreach (var d in domains)
        {
            vocabulary.UnionWith(Split(d.Name));
            foreach (var m in d.Models)
            {
                vocabulary.UnionWith(Split(Words(m.Name)));
                foreach (var a in m.Aliases) vocabulary.UnionWith(Split(a.Value));
            }
        }
        foreach (var token in clause.Take(3))
        {
            var word = FederationLexicon.Singular(token.Lower);
            if (word.Length < 4 || vocabulary.Contains(word)) continue;
            foreach (var known in vocabulary)
                if (known.StartsWith(word, StringComparison.Ordinal) || (word.Length >= 5 && !word.StartsWith(known, StringComparison.Ordinal) && OneSlip(word, known))) return known;
        }
        return null;
    }

    /// <summary>One inserted, dropped or changed character, or two neighbours swapped.</summary>
    private static bool OneSlip(string a, string b)
    {
        if (Math.Abs(a.Length - b.Length) > 1) return false;
        var i = 0;
        while (i < a.Length && i < b.Length && a[i] == b[i]) i++;
        if (a.Length > b.Length) return a[(i + 1)..] == b[i..];
        if (a.Length < b.Length) return a[i..] == b[(i + 1)..];
        if (i == a.Length) return false;
        if (a[(i + 1)..] == b[(i + 1)..]) return true;
        return i + 1 < a.Length && a[i] == b[i + 1] && a[i + 1] == b[i] && a[(i + 2)..] == b[(i + 2)..];
    }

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
        // A capability with no predicate answers only to its record's names: "due invoices" must not mean all invoices.
        var phrases = capability.Where.Count == 0
            ? new[] { model.Name }.Concat(capability.Aliases.Select(a => a.Value)).Concat(capability.IntentExamples)
                .Concat(model.Aliases.Select(a => a.Value))
            : new[] { Words(capability.Name), capability.Description, model.Name, model.Description }
                .Concat(capability.Aliases.Select(a => a.Value)).Concat(capability.IntentExamples)
                .Concat(model.Aliases.Select(a => a.Value)).Concat(model.Properties.Select(p => Words(p.Name)))
                .Concat(capability.Where.SelectMany(p => p.Values.Append(p.Value)));
        var vocabulary = phrases.SelectMany(Split).Select(Stem).ToHashSet(StringComparer.Ordinal);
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
