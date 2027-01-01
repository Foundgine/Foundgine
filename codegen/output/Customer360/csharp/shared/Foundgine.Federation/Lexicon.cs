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

    public static Segments Segment(string intent) => Segment(intent, new HashSet<string>());

    private static Segments Segment(string intent, IReadOnlySet<string> alsoSeparators)
    {
        var clauses = new List<IReadOnlyList<Token>>();
        var current = new List<Token>();
        var disjunctive = false;
        Token? previous = null;
        foreach (var t in Tokens(intent))
        {
            var punctuation = previous is not null && Punctuation().IsMatch(intent[previous.End..t.Start]);
            var separator = Separators.Contains(t.Lower) || alsoSeparators.Contains(t.Lower);
            if (punctuation || separator)
            {
                if (current.Count > 0) clauses.Add(current.ToArray());
                current.Clear();
            }
            if (t.Lower == "or") disjunctive = true;
            if (!separator && !(current.Count == 0 && Filler.Contains(t.Lower))) current.Add(t);
            previous = t;
        }
        if (current.Count > 0) clauses.Add(current.ToArray());
        return new Segments(clauses, disjunctive);
    }

    private static readonly HashSet<string> Conjunctions = new(StringComparer.Ordinal) { "and", "plus", "also", "but" };

    /// <summary>True when "or", and nothing that means "and", joins every pair of conditions and appears nowhere else.</summary>
    internal static bool OnlyAlternatives(string intent, IReadOnlyList<IReadOnlyList<Token>> conditions)
    {
        if (conditions.Count < 2) return false;
        if (Tokens(intent).Count(t => t.Lower == "or") != conditions.Count - 1) return false;
        for (var i = 1; i < conditions.Count; i++)
        {
            var from = conditions[i - 1][^1].End;
            var gap = intent[from..conditions[i][0].Start];
            var words = Tokens(gap);
            if (words.All(t => t.Lower != "or") || words.Any(t => Conjunctions.Contains(t.Lower)) || Punctuation().IsMatch(gap)) return false;
        }
        return true;
    }

    /// <summary>The negations that can exclude a whole condition. Every other negator is refused.</summary>
    private static readonly HashSet<string> Excluders = ["without", "no", "not", "neither"];
    /// <summary>Everything that may stand between two conditions of a negated request; "all", "only" and the like change its meaning.</summary>
    private static readonly HashSet<string> Links = ["who", "that", "which", "with", "have", "has", "had", "are", "is",
        "and", "but", "or", "nor", "without", "no", "not", "neither", "any", "a", "an", "the"];
    /// <summary>"no less than" and "not both" qualify a value or a pair; they do not exclude a condition.</summary>
    private static readonly HashSet<string> Qualified = ["less", "more", "fewer", "greater", "equal", "both", "all", "every", "only", "just"];
    private static readonly HashSet<string> Determiners = ["any", "a", "an", "the"];

    /// <summary>
    /// A negated request read as conditions to include and to exclude. <c>Status</c> is null when it was understood, and
    /// <c>Excluded</c> then holds the start offset of every clause whose records rule a subject out.
    /// </summary>
    internal sealed record Exclusion(Segments? Segments, IReadOnlySet<int> Excluded, string? Status, string Message);

    private static Exclusion Refuse(string status, string message) => new(null, new HashSet<int>(), status, message);

    /// <summary>
    /// Reads "without a or b", "neither a nor b", "with a but no b" and "who are not a". A negation applies to a whole
    /// condition of the subject. Wording with a second reading is asked about, and anything else is refused.
    /// </summary>
    internal static Exclusion Exclusions(string intent)
    {
        var text = intent.Replace('\u2019', '\'');
        var unsupported = Refuse("UNSUPPORTED", $"This negation is not supported ('{Negation(intent)}').");
        var unclear = Refuse("NEEDS_CLARIFICATION",
            "It is unclear what the negation covers; say it as 'with ... but without ...' or 'neither ... nor ...'.");
        var all = Tokens(text);
        for (var i = 0; i < all.Count; i++)
        {
            var word = all[i].Lower;
            if (!Excluders.Contains(word) && word != "nor" && (Negators.Contains(word) || word.EndsWith("n't", StringComparison.Ordinal)
                    || word.StartsWith("non-", StringComparison.Ordinal) || (word == "other" && i + 1 < all.Count && all[i + 1].Lower == "than")))
                return unsupported;
            if (word == "not" && i + 1 < all.Count && all[i + 1].Lower == "both") return unsupported;
        }
        var segments = Segment(intent, new HashSet<string>(Excluders, StringComparer.Ordinal) { "nor" });
        var clauses = segments.Clauses;
        if (clauses.Count < 2) return unsupported;

        var excluded = new HashSet<int>();
        bool previous = false, openNeither = false, neitherList = false, alternative = false, badOr = false;
        var used = 0;
        for (var i = 1; i < clauses.Count; i++)
        {
            int from = clauses[i - 1][^1].End, to = clauses[i][0].Start;
            var gap = Tokens(intent[from..to]).Select(t => t.Lower).ToArray();
            if (gap.Any(w => !Links.Contains(w))) return unsupported;
            if (Punctuation().IsMatch(intent[from..to])) return unclear;
            var negators = gap.Where(Excluders.Contains).ToArray();
            used += negators.Length + gap.Count(w => w == "nor");
            var core = gap.Where(w => !Determiners.Contains(w)).ToArray();
            bool negated;
            if (negators.Length > 1) return unsupported;
            if (negators.Length == 1)
            {
                var negator = negators[0];
                if (Qualified.Contains(clauses[i][0].Lower)) return unsupported;
                // "with not overdue invoices" may ask for an invoice that is not overdue.
                if (negator == "not" && (gap.Contains("with") || !gap.Any(w => w is "and" or "but" or "who" or "that" or "are" or "is")))
                    return unsupported;
                if (gap.Contains("or") || gap.Contains("nor") || openNeither) return unclear;
                // A negation inside a negation ("without an invoice that has no payment") is about records, not subjects.
                if (i > 1 && !gap.Contains("and") && !gap.Contains("but")) return previous ? unsupported : unclear;
                openNeither = negator == "neither";
                neitherList = openNeither;
                negated = true;
            }
            else if (core is ["nor"])
            {
                if (!previous) return unsupported;
                openNeither = false;
                negated = true;
            }
            else if (previous && core is ["or"])
            {
                if (neitherList) return unclear;
                negated = true;
                alternative = true;
            }
            else
            {
                if (gap.Contains("or") || gap.Contains("nor")) badOr = true;
                if (openNeither) return unclear;
                var resumes = gap.Contains("but") || (gap.Contains("and")
                    && gap.Any(w => w is "with" or "have" or "has" or "had" or "who" or "are" or "is"));
                if (previous && !resumes) return unclear;
                negated = false;
                neitherList = false;
            }
            if (negated) excluded.Add(clauses[i][0].Start);
            previous = negated;
        }
        // A negator before the subject or after the last condition excludes nothing that can be named.
        var written = all.Count(t => Excluders.Contains(t.Lower) || t.Lower == "nor");
        if (written != used || excluded.Count == 0) return unsupported;
        if (badOr) return unsupported;
        if (openNeither) return unclear;
        return new Exclusion(new Segments(clauses, segments.Disjunctive && !alternative), excluded, null, "");
    }

    public static WorkflowIntentComposer.Requirement Requirement(string id, string intent, IReadOnlyList<Token> tokens, IReadOnlyList<string> dependsOn)
    {
        int start = tokens[0].Start, end = tokens[^1].End;
        return new WorkflowIntentComposer.Requirement(id, intent[start..end], start, end, dependsOn.ToArray());
    }
}
