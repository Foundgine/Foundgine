using System.Text.RegularExpressions;
using Foundgine.Benchmarks.Customer360.Contracts;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>One scoring rule for every arm: status must match; for answered scenarios the identities found in the evidence must equal the expected set exactly.</summary>
public static partial class ScenarioScorer
{
    [GeneratedRegex(@"CUST-\d+", RegexOptions.IgnoreCase)]
    private static partial Regex IdentityPattern();

    public static bool IsCorrect(Scenario scenario, string status, string answer, IReadOnlyList<string> evidence)
    {
        var outcomes = new[] { new AcceptedOutcome(scenario.ExpectedStatus, scenario.ExpectedIdentities ?? []) }
            .Concat(scenario.AcceptedOutcomes ?? []);
        var actual = evidence.SelectMany(e => IdentityPattern().Matches(e).Select(m => m.Value.ToUpperInvariant())).ToHashSet(StringComparer.Ordinal);
        if (!outcomes.Any(o => string.Equals(status, o.Status, StringComparison.Ordinal)
                && (o.Identities.Count == 0 || actual.SetEquals(o.Identities.Select(x => x.ToUpperInvariant())))))
            return false;
        var haystack = answer + " " + string.Join(" ", evidence);
        return scenario.RequiredTerms.All(t => haystack.Contains(t, StringComparison.OrdinalIgnoreCase));
    }
}
