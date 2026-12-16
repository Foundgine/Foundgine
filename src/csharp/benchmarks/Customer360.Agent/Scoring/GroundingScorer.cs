using Foundgine.Benchmarks.Customer360.Lexical;

namespace Foundgine.Benchmarks.Customer360.Scoring;

public sealed record GroundingObservation(string GroupId, string Prompt, string ActualSignature, string Status);
public sealed record GroupConsistency(string GroupId, int Cases, int Matching, double Consistency, bool Passed);
public sealed record GroundingScore(int ExpectedCases, int ObservedCases, int CorrectSignatures, double Accuracy, IReadOnlyList<GroupConsistency> Groups);

public static class GroundingScorer
{
    /// <summary>Missing cases count as incorrect; duplicate observations fail closed instead of inflating scores.</summary>
    public static GroundingScore Score(IEnumerable<PermutationCase> expected, IEnumerable<GroundingObservation> actual)
    {
        var expectedCases = expected.ToArray();
        var observations = actual.ToArray();
        var duplicate = observations.GroupBy(x => x.Prompt, StringComparer.Ordinal).FirstOrDefault(g => g.Count() > 1);
        if (duplicate is not null) throw new InvalidDataException($"Duplicate grounding result for prompt: {duplicate.Key}");
        var actualByPrompt = observations.ToDictionary(x => x.Prompt, StringComparer.Ordinal);
        var expectedPrompts = expectedCases.Select(x => x.Prompt).ToHashSet(StringComparer.Ordinal);
        var unexpected = actualByPrompt.Keys.Where(x => !expectedPrompts.Contains(x)).ToArray();
        if (unexpected.Length != 0)
            throw new InvalidDataException($"Unexpected grounding result(s): {string.Join("; ", unexpected.Take(5))}");
        var matches = expectedCases.Count(x => actualByPrompt.TryGetValue(x.Prompt, out var result) &&
            result.GroupId == x.GroupId && StringComparer.Ordinal.Equals(x.ExpectedSignature, result.ActualSignature));
        var groups = expectedCases.GroupBy(x => x.GroupId, StringComparer.Ordinal).Select(g =>
        {
            var valid = g.Count(x => actualByPrompt.TryGetValue(x.Prompt, out var result) &&
                result.GroupId == x.GroupId && StringComparer.Ordinal.Equals(x.ExpectedSignature, result.ActualSignature));
            var ratio = g.Any() ? (double)valid / g.Count() : 0;
            return new GroupConsistency(g.Key, g.Count(), valid, ratio, ratio == 1d);
        }).ToArray();
        return new GroundingScore(expectedCases.Length, observations.Length, matches, expectedCases.Length == 0 ? 0 : (double)matches / expectedCases.Length, groups);
    }
}
