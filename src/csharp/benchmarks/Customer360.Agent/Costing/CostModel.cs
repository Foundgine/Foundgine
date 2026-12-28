using Foundgine.Benchmarks.Customer360.Contracts;
using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;

namespace Foundgine.Benchmarks.Customer360.Costing;

/// <summary>USD per one million tokens for one model, supplied by the operator from the provider's current price list.</summary>
public sealed class ModelPrice
{
    public string Model { get; set; } = "";
    public decimal InputPerMillion { get; set; }
    public decimal CachedInputPerMillion { get; set; }
    public decimal OutputPerMillion { get; set; }
    /// <summary>Reasoning tokens are normally billed at the output rate; set only if the provider differs.</summary>
    public decimal? ReasoningPerMillion { get; set; }
    public string PriceSource { get; set; } = "";
    public string PriceDate { get; set; } = "";
}

/// <summary>Per-operation infrastructure cost for an arm: measured compute seconds times an operator-supplied rate.</summary>
public sealed class InfrastructureRate
{
    public string Arm { get; set; } = "";
    public decimal UsdPerComputeSecond { get; set; }
    public decimal UsdPerToolCall { get; set; }
    public string Basis { get; set; } = "";
}

public sealed class CostConfiguration
{
    public List<ModelPrice> Models { get; set; } = [];
    public List<InfrastructureRate> Infrastructure { get; set; } = [];

    public static CostConfiguration Load(string path)
    {
        var yaml = new DeserializerBuilder().WithNamingConvention(CamelCaseNamingConvention.Instance).IgnoreUnmatchedProperties().Build();
        var config = yaml.Deserialize<CostConfiguration>(File.ReadAllText(path)) ?? throw new InvalidDataException("Empty cost configuration.");
        config.Validate();
        return config;
    }

    public void Validate()
    {
        foreach (var m in Models)
        {
            if (string.IsNullOrWhiteSpace(m.Model) || string.IsNullOrWhiteSpace(m.PriceSource) || string.IsNullOrWhiteSpace(m.PriceDate))
                throw new InvalidDataException("Every model price needs model, priceSource and priceDate; unsourced prices are rejected.");
            if (m.InputPerMillion < 0 || m.OutputPerMillion < 0 || m.CachedInputPerMillion < 0)
                throw new InvalidDataException($"Negative price for model '{m.Model}'.");
        }
        foreach (var i in Infrastructure)
            if (string.IsNullOrWhiteSpace(i.Arm) || string.IsNullOrWhiteSpace(i.Basis))
                throw new InvalidDataException("Every infrastructure rate needs arm and a stated basis.");
    }
}

public sealed record OperationCost(string ScenarioId, string Arm, decimal InferenceUsd, decimal InfrastructureUsd)
{
    public decimal TotalUsd => InferenceUsd + InfrastructureUsd;
}

public static class CostCalculator
{
    /// <summary>
    /// Prices one result. Fails closed: a model-using result without provider-reported usage, a missing model price or a
    /// missing infrastructure rate is an error, never a zero or an estimate. Arms that call no model must report
    /// ProviderReported usage with zero model calls (a deterministic baseline legitimately costs zero inference).
    /// </summary>
    public static OperationCost Price(ScenarioResult result, CostConfiguration config)
    {
        var usage = result.Usage ?? throw new InvalidOperationException(
            $"{result.Arm}/{result.ScenarioId}: no usage recorded; cost cannot be published.");
        if (!usage.ProviderReported)
            throw new InvalidOperationException($"{result.Arm}/{result.ScenarioId}: usage is not provider-reported; refusing to publish it as actual cost.");

        decimal inference = 0m;
        if (usage.ModelCalls > 0)
        {
            var price = config.Models.FirstOrDefault(x => string.Equals(x.Model, usage.Model, StringComparison.OrdinalIgnoreCase))
                ?? throw new InvalidOperationException($"{result.Arm}/{result.ScenarioId}: no price configured for model '{usage.Model}'.");
            var uncached = Math.Max(0, usage.InputTokens - usage.CachedInputTokens);
            var reasoningRate = price.ReasoningPerMillion ?? price.OutputPerMillion;
            // Output tokens are assumed to exclude reasoning tokens only when the provider reports them separately.
            inference = (uncached * price.InputPerMillion + usage.CachedInputTokens * price.CachedInputPerMillion
                       + usage.OutputTokens * price.OutputPerMillion + usage.ReasoningTokens * reasoningRate) / 1_000_000m;
        }

        var rate = config.Infrastructure.FirstOrDefault(x => string.Equals(x.Arm, result.Arm, StringComparison.OrdinalIgnoreCase))
            ?? throw new InvalidOperationException($"{result.Arm}: no infrastructure rate configured.");
        var infra = (decimal)(result.ElapsedMilliseconds / 1000.0) * rate.UsdPerComputeSecond + usage.ToolCalls * rate.UsdPerToolCall;
        return new OperationCost(result.ScenarioId, result.Arm, inference, infra);
    }
}

public sealed record ArmCostSummary(string Arm, int Operations, int Correct, long InputTokens, long OutputTokens,
    long CachedTokens, long ReasoningTokens, int ModelCalls, int ToolCalls, decimal InferenceUsd, decimal InfrastructureUsd)
{
    public decimal TotalUsd => InferenceUsd + InfrastructureUsd;
    public decimal UsdPerOperation => Operations == 0 ? 0m : TotalUsd / Operations;
    public decimal UsdPer1000Operations => UsdPerOperation * 1000m;
    /// <summary>The honest unit: cost per successfully completed (correct) operation.</summary>
    public decimal? UsdPerCorrectOperation => Correct == 0 ? null : TotalUsd / Correct;
}

public static class CostReport
{
    public static IReadOnlyList<ArmCostSummary> Summarize(IEnumerable<ScenarioResult> results, CostConfiguration config)
    {
        var all = results.ToList();
        // Same scenarios in every arm, otherwise the comparison is not like for like.
        var sets = all.GroupBy(x => x.Arm).ToDictionary(g => g.Key, g => g.Select(x => x.ScenarioId).Order().ToArray());
        if (sets.Values.Select(v => string.Join("|", v)).Distinct().Count() > 1)
            throw new InvalidOperationException("Arms executed different scenario sets; cost comparison blocked.");

        return all.GroupBy(x => x.Arm).Select(g =>
        {
            var priced = g.Select(r => (r, c: CostCalculator.Price(r, config))).ToList();
            var u = g.Select(r => r.Usage!).ToList();
            return new ArmCostSummary(g.Key, priced.Count, g.Count(r => r.Correct),
                u.Sum(x => x.InputTokens), u.Sum(x => x.OutputTokens), u.Sum(x => x.CachedInputTokens), u.Sum(x => x.ReasoningTokens),
                u.Sum(x => x.ModelCalls), u.Sum(x => x.ToolCalls),
                priced.Sum(x => x.c.InferenceUsd), priced.Sum(x => x.c.InfrastructureUsd));
        }).OrderBy(x => x.Arm, StringComparer.Ordinal).ToArray();
    }

    /// <summary>Correct answers per scenario category, so business accuracy is never blended with wording or guardrail behaviour.</summary>
    public static string CorrectByCategory(IEnumerable<ScenarioResult> results)
    {
        var all = results.ToList();
        var categories = all.Select(x => x.Category).Distinct().Order(StringComparer.Ordinal).ToArray();
        var sb = new System.Text.StringBuilder();
        sb.AppendLine("| Arm | " + string.Join(" | ", categories) + " |");
        sb.AppendLine("| --- |" + string.Concat(categories.Select(_ => " --- |")));
        foreach (var arm in all.GroupBy(x => x.Arm).OrderBy(g => g.Key, StringComparer.Ordinal))
            sb.AppendLine($"| {arm.Key} | " + string.Join(" | ", categories.Select(c => $"{arm.Count(x => x.Category == c && x.Correct)} of {arm.Count(x => x.Category == c)}")) + " |");
        return sb.ToString();
    }

    /// <summary>Wall-clock time per question. The arms that call no model are warmed up first; their first call is shown apart.</summary>
    public static string TimeByArm(IEnumerable<ScenarioResult> results)
    {
        var sb = new System.Text.StringBuilder();
        sb.AppendLine("| Arm | First call ms | Median ms | p95 ms | Total s |");
        sb.AppendLine("| --- | --- | --- | --- | --- |");
        foreach (var arm in results.GroupBy(x => x.Arm).OrderBy(g => g.Key, StringComparer.Ordinal))
        {
            var times = arm.Select(x => x.ElapsedMilliseconds).Order().ToArray();
            double At(double p) => times[Math.Max(0, (int)Math.Ceiling(p * times.Length) - 1)];
            var firsts = arm.Where(x => x.FirstCallMilliseconds is not null).Select(x => x.FirstCallMilliseconds!.Value).Distinct().Order().ToArray();
            var first = firsts.Length == 0 ? "not warmed up" : firsts[(firsts.Length - 1) / 2].ToString("0.0", System.Globalization.CultureInfo.InvariantCulture);
            sb.AppendLine(string.Create(System.Globalization.CultureInfo.InvariantCulture,
                $"| {arm.Key} | {first} | {At(0.5):0.0} | {At(0.95):0.0} | {times.Sum() / 1000:0.00} |"));
        }
        return sb.ToString();
    }

    /// <summary>Median elapsed ms of each scenario in each arm, so the C# and Java columns can be read side by side.</summary>
    public static string TimeByScenario(IEnumerable<ScenarioResult> results)
    {
        var all = results.ToList();
        var arms = all.Select(x => x.Arm).Distinct().Order(StringComparer.Ordinal).ToArray();
        var sb = new System.Text.StringBuilder();
        sb.AppendLine("| Scenario (median elapsed ms) | " + string.Join(" | ", arms) + " |");
        sb.AppendLine("| --- |" + string.Concat(arms.Select(_ => " --- |")));
        foreach (var scenario in all.GroupBy(x => x.ScenarioId))
            sb.AppendLine($"| {scenario.Key} | " + string.Join(" | ", arms.Select(arm =>
            {
                var times = scenario.Where(x => x.Arm == arm).Select(x => x.ElapsedMilliseconds).Order().ToArray();
                return times.Length == 0 ? "n/a" : times[(times.Length - 1) / 2].ToString("0.0", System.Globalization.CultureInfo.InvariantCulture);
            })) + " |");
        return sb.ToString();
    }

    /// <summary>Scenarios where an arm and its "-java" twin gave a different status, verdict or set of customers.</summary>
    public static string LanguageDifferences(IEnumerable<ScenarioResult> results)
    {
        static string Summary(ScenarioResult r) => r.Status + (r.Correct ? " correct " : " incorrect ") + string.Join(",",
            r.Evidence.SelectMany(e => System.Text.RegularExpressions.Regex.Matches(e, @"CUST-\d+").Select(m => m.Value)).Distinct().Order(StringComparer.Ordinal));
        var all = results.ToList();
        var java = all.Where(r => r.Arm.EndsWith("-java", StringComparison.Ordinal)).ToList();
        if (java.Count == 0) return "Java arms were not run.";
        var differences = java.SelectMany(j => all.Where(c => c.Arm + "-java" == j.Arm && c.ScenarioId == j.ScenarioId && Summary(c) != Summary(j))
            .Select(c => $"- {c.Arm} / {c.ScenarioId}: C# {Summary(c)}; Java {Summary(j)}")).Distinct().ToList();
        return differences.Count == 0 ? "Every scenario had the same status, verdict and customers in C# and Java."
            : "C# and Java differ:\n" + string.Join("\n", differences);
    }

    public static string ToMarkdown(IReadOnlyList<ArmCostSummary> rows, CostConfiguration config)
    {
        var sb = new System.Text.StringBuilder();
        sb.AppendLine("| Arm | Ops | Correct | Input tok | Cached tok | Output tok | Reasoning tok | Model calls | Tool calls | Inference $ | Infra $ | $/op | $/1,000 ops | $/correct op |");
        sb.AppendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |");
        foreach (var r in rows)
            sb.AppendLine($"| {r.Arm} | {r.Operations} | {r.Correct} | {r.InputTokens} | {r.CachedTokens} | {r.OutputTokens} | {r.ReasoningTokens} | {r.ModelCalls} | {r.ToolCalls} | {r.InferenceUsd:F6} | {r.InfrastructureUsd:F6} | {r.UsdPerOperation:F6} | {r.UsdPer1000Operations:F4} | {(r.UsdPerCorrectOperation?.ToString("F6") ?? "n/a")} |");
        sb.AppendLine();
        sb.AppendLine("Prices: " + string.Join("; ", config.Models.Select(m => $"{m.Model} (source {m.PriceSource}, {m.PriceDate})")));
        sb.AppendLine("Infrastructure basis: " + string.Join("; ", config.Infrastructure.Select(i => $"{i.Arm}: {i.Basis}")));
        return sb.ToString();
    }
}
