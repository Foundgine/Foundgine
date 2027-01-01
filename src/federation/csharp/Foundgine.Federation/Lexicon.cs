using System.Text.RegularExpressions;
using Foundgine.Workflow;

namespace Foundgine.Federation;

/// <summary>
/// Deterministic lexical helpers: text normalization for grounding and a span-preserving clause interpreter.
/// The interpreter is a provider boundary; its proposal is untrusted and validated by <see cref="WorkflowIntentComposer.Validate"/>.
/// Mirrors the Java <c>Lexicon</c> class.
/// </summary>
public static partial class FederationLexicon
{
    [GeneratedRegex("[A-Za-z0-9]+(?:['-][A-Za-z0-9]+)*", RegexOptions.CultureInvariant)]
    private static partial Regex Word();
    [GeneratedRegex("[a-z0-9]+", RegexOptions.CultureInvariant)]
    private static partial Regex NormalToken();
    [GeneratedRegex("[,;.?!]", RegexOptions.CultureInvariant)]
    private static partial Regex Punctuation();

    internal static readonly HashSet<string> Separators = ["who", "that", "which", "with", "and", "having", "have", "has", "had",
        "are", "is", "also", "but", "plus", "where", "whose", "or"];
    internal static readonly HashSet<string> Filler = ["show", "me", "list", "find", "get", "give", "all", "the", "any", "please",
        "display", "return", "our", "my", "i", "want", "to", "see", "a", "an", "us", "do", "does", "there"];
    internal static readonly HashSet<string> Stop = BuildStop();

    private static HashSet<string> BuildStop()
    {
        var s = new HashSet<string>(Separators, StringComparer.Ordinal);
        s.UnionWith(Filler);
        s.UnionWith(["of", "at", "in", "on", "for", "by", "from", "their", "them", "those", "these", "some"]);
        s.Remove("or");
        return s;
    }

    public sealed record Token(string Raw, string Lower, int Start, int End);
    public sealed record Segments(IReadOnlyList<IReadOnlyList<Token>> Clauses, bool Disjunctive);

    public static IReadOnlyList<Token> Tokens(string text) =>
        Word().Matches(text).Select(m => new Token(m.Value, m.Value.ToLowerInvariant(), m.Index, m.Index + m.Length)).ToArray();

    /// <summary>Lowercase, drop stop words, singularize. Used identically for requirement text and declared vocabulary.</summary>
    public static string Normalize(string? text) => text is null ? "" :
        string.Join(" ", NormalToken().Matches(text.ToLowerInvariant()).Select(m => m.Value).Where(t => !Stop.Contains(t)).Select(Singular));

    internal static string Singular(string t)
    {
        if (t.Length > 4 && t.EndsWith("ies", StringComparison.Ordinal)) return t[..^3] + "y";
        if (t.Length > 3 && t.EndsWith('s') && !t.EndsWith("ss", StringComparison.Ordinal) && !t.EndsWith("us", StringComparison.Ordinal)) return t[..^1];
        return t;
    }

    private static readonly HashSet<string> Negators = ["without", "no", "not", "never", "neither", "nor", "none",
        "except", "excluding", "exclude", "excluded", "lack", "lacks", "lacking", "zero", "nothing", "nobody", "minus",
        "unless", "cannot"];

    /// <summary>
    /// The first word that negates part of the request, or null. No published capability is negated and grounding
    /// ignores these words, so a negated request would run as its opposite. It is therefore refused.
    /// </summary>
    public static string? Negation(string intent)
    {
        var tokens = Tokens(intent.Replace('\u2019', '\''));
        for (var i = 0; i < tokens.Count; i++)
        {
            var word = tokens[i].Lower;
            if (Negators.Contains(word) || word.EndsWith("n't", StringComparison.Ordinal)
                || word.StartsWith("non-", StringComparison.Ordinal)) return tokens[i].Raw;
            if (word == "other" && i + 1 < tokens.Count && tokens[i + 1].Lower == "than") return "other than";
        }
        return null;
    }

    public static Segments Segment(string intent)
    {
        var clauses = new List<IReadOnlyList<Token>>();
        var current = new List<Token>();
        var disjunctive = false;
        Token? previous = null;
        foreach (var t in Tokens(intent))
        {
            var punctuation = previous is not null && Punctuation().IsMatch(intent[previous.End..t.Start]);
            if (punctuation || Separators.Contains(t.Lower))
            {
                if (current.Count > 0) clauses.Add(current.ToArray());
                current.Clear();
            }
            if (t.Lower == "or") disjunctive = true;
            if (!Separators.Contains(t.Lower) && !(current.Count == 0 && Filler.Contains(t.Lower))) current.Add(t);
            previous = t;
        }
        if (current.Count > 0) clauses.Add(current.ToArray());
        return new Segments(clauses, disjunctive);
    }

    public static WorkflowIntentComposer.Requirement Requirement(string id, string intent, IReadOnlyList<Token> tokens, IReadOnlyList<string> dependsOn)
    {
        int start = tokens[0].Start, end = tokens[^1].End;
        return new WorkflowIntentComposer.Requirement(id, intent[start..end], start, end, dependsOn.ToArray());
    }
}
