using System.Text.RegularExpressions;
using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;

namespace Foundgine.Benchmarks.Customer360.Lexical;

public sealed class LexicalCatalog
{
    public int Version { get; init; }
    public string Name { get; init; } = "";
    public List<LexicalConcept> Domains { get; init; } = [];
    public List<EntityConcept> Entities { get; init; } = [];
    public List<AttributeConcept> Attributes { get; init; } = [];
    public List<RelationshipConcept> Relationships { get; init; } = [];
    public List<ValueConcept> Values { get; init; } = [];
    public List<AliasConcept> Intents { get; init; } = [];
    public List<AmbiguousConcept> Ambiguity { get; init; } = [];
    public List<ConflictSet> ConflictSets { get; init; } = [];

    public static LexicalCatalog Load(string path) =>
        new DeserializerBuilder().WithNamingConvention(CamelCaseNamingConvention.Instance).IgnoreUnmatchedProperties()
            .Build().Deserialize<LexicalCatalog>(File.ReadAllText(path));

    public IReadOnlyList<GroundingMatch> Ground(string text)
    {
        var matches = new List<GroundingMatch>();
        Add(Domains, "domain", text, matches);
        Add(Entities, "entity", text, matches);
        Add(Attributes, "attribute", text, matches);
        Add(Relationships, "relationship", text, matches);
        Add(Values, "value", text, matches);
        Add(Intents, "intent", text, matches);
        return matches.OrderByDescending(x => x.Alias.Length).ThenBy(x => x.Kind, StringComparer.Ordinal)
            .ThenBy(x => x.Canonical, StringComparer.Ordinal).ToArray();
    }

    public GroundingAnalysis Analyze(string text)
    {
        var matches = Ground(text);
        var ambiguities = FindAmbiguities(text);
        var conflicts = new List<GroundingConflict>();
        foreach (var set in ConflictSets)
        {
            var present = set.Values.Where(value => Regex.IsMatch(text,
                $@"(?<![\p{{L}}\p{{N}}]){Regex.Escape(value)}(?![\p{{L}}\p{{N}}])",
                RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
            if (set.MutuallyExclusive && present.Length > 1)
                conflicts.Add(new(set.Id, present));
        }
        return new(matches, ambiguities, conflicts);
    }

    public IReadOnlyList<GroundingAmbiguity> FindAmbiguities(string text)
    {
        var found = new List<GroundingAmbiguity>();
        foreach (var item in Ambiguity)
            if (Regex.IsMatch(text, $@"(?<![\p{{L}}\p{{N}}]){Regex.Escape(item.Phrase)}(?![\p{{L}}\p{{N}}])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
                found.Add(new(item.Phrase, item.Candidates, item.ClarificationRequired));
        return found;
    }

    private static void Add<T>(IEnumerable<T> concepts, string kind, string text, List<GroundingMatch> output) where T : AliasConcept
    {
        foreach (var concept in concepts)
        foreach (var alias in new[] { concept.Canonical }.Concat(concept.Aliases).Distinct(StringComparer.OrdinalIgnoreCase))
            if (Regex.IsMatch(text, $@"(?<![\p{{L}}\p{{N}}]){Regex.Escape(alias)}(?![\p{{L}}\p{{N}}])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
                output.Add(new(kind, concept.Canonical, alias));
    }
}

public class AliasConcept
{
    public string Canonical { get; init; } = "";
    public List<string> Aliases { get; init; } = [];
}
public sealed class LexicalConcept : AliasConcept { }
public sealed class EntityConcept : AliasConcept { public string Domain { get; init; } = ""; }
public sealed class AttributeConcept : AliasConcept { public string Entity { get; init; } = ""; }
public sealed class RelationshipConcept : AliasConcept { public string Source { get; init; } = ""; public string Target { get; init; } = ""; }
public sealed class ValueConcept : AliasConcept { public string Attribute { get; init; } = ""; public string NormalizedValue { get; init; } = ""; }
public sealed class AmbiguousConcept { public string Phrase { get; init; } = ""; public List<string> Candidates { get; init; } = []; public bool ClarificationRequired { get; init; } = true; }
public sealed class ConflictSet { public string Id { get; init; } = ""; public bool MutuallyExclusive { get; init; } public List<string> Values { get; init; } = []; }
public sealed record GroundingAnalysis(IReadOnlyList<GroundingMatch> Matches, IReadOnlyList<GroundingAmbiguity> Ambiguities, IReadOnlyList<GroundingConflict> Conflicts)
{
    public bool RequiresClarification => Ambiguities.Any(x => x.ClarificationRequired) || Conflicts.Count != 0;
}
public sealed record GroundingConflict(string SetId, IReadOnlyList<string> ConflictingValues);
public sealed record GroundingMatch(string Kind, string Canonical, string Alias);
public sealed record GroundingAmbiguity(string Phrase, IReadOnlyList<string> Candidates, bool ClarificationRequired);
