using System.Diagnostics;
using System.Text.Json;
using Foundgine.Benchmarks.Customer360.Contracts;
using Foundgine.Benchmarks.Customer360.Infrastructure;
using Microsoft.Agents.AI;
using Microsoft.Extensions.AI;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// One Microsoft Agent Framework agent with one narrow tool per domain capability (the conventional tool surface). The agent plans,
/// calls the tools and intersects the rows itself. Every tool adapter calls the shared authorization gate, takes caller and tenant from the
/// host context (never from model arguments) and forwards the host bearer token to the independently secured domain.
/// </summary>
public sealed class MafSingleAgentArm : ICustomer360BenchmarkArm, IDisposable
{
    private readonly DomainToolkit toolkit;
    private readonly UsageRecordingChatClient recorder;
    private readonly string configuredModel;

    public string Id => "maf-agent";

    public MafSingleAgentArm(string definitionsRoot, IChatClient providerClient, string configuredModel)
    {
        toolkit = new DomainToolkit(definitionsRoot);
        recorder = new UsageRecordingChatClient(providerClient);
        this.configuredModel = configuredModel;
    }

    public async Task<ScenarioResult> ExecuteAsync(Scenario scenario, ArmExecutionContext context)
    {
        var started = Stopwatch.GetTimestamp();
        var toolCalls = 0;
        recorder.Reset();
        try
        {
            // Tools are built per run so each closes over the host-owned caller context; the model supplies no identity argument.
            var tools = toolkit.CreateTools(context, () => Interlocked.Increment(ref toolCalls));

            var agent = new ChatClientAgent(recorder, new ChatClientAgentOptions
            {
                Name = "customer360-single-agent",
                ChatOptions = new ChatOptions { Instructions = AnswerContract.SystemPrompt + AnswerContract.ToolNote + toolkit.Briefing(context.AsOf), Tools = tools, Temperature = 0 }
            });

            var run = await agent.RunAsync(scenario.Prompt, cancellationToken: context.CancellationToken);
            var parsed = AgentAnswer.Parse(run.Text);
            var correct = ScenarioScorer.IsCorrect(scenario, parsed.Status, parsed.Answer, parsed.Evidence);
            return Result(scenario, parsed.Status, parsed.Answer, parsed.Evidence, started, toolCalls, correct, null);
        }
        catch (Exception e) when (e is not OperationCanceledException)
		{
			var status = e is UnauthorizedAccessException
				? "denied"
				: "error";

			return Result(
				scenario,
				status,
				"",
				[],
				started,
				toolCalls,
				false,
				e.Message);
		}
    }

    private ScenarioResult Result(Scenario s, string status, string answer, IReadOnlyList<string> evidence, long started, int toolCalls, bool correct, string? error)
    {
        var usage = new ProviderUsage(recorder.InputTokens, recorder.OutputTokens, recorder.CachedInputTokens, recorder.ReasoningTokens,
            recorder.ModelCalls, toolCalls, recorder.AllCallsReportedUsage && recorder.ModelCalls > 0, recorder.ModelId ?? configuredModel);
        return new ScenarioResult(s.Id, Id, status, answer, evidence, (int)usage.InputTokens, (int)usage.OutputTokens,
            (int)(usage.InputTokens + usage.OutputTokens), Stopwatch.GetElapsedTime(started).TotalMilliseconds, correct, error, usage);
    }

    public void Dispose() => toolkit.Dispose();
}

/// <summary>Parses the single JSON object the answer contract demands. Anything else is an invalid answer, never a guess.</summary>
public static class AgentAnswer
{
    public sealed record Parsed(string Status, string Answer, IReadOnlyList<string> Evidence);

    public static Parsed Parse(string text)
    {
        var start = text.IndexOf('{'); var end = text.LastIndexOf('}');
        if (start < 0 || end < start) return new("invalid", text, []);
        try
        {
            using var doc = JsonDocument.Parse(text[start..(end + 1)]);
            var root = doc.RootElement;
            var evidence = root.TryGetProperty("evidence", out var e) && e.ValueKind == JsonValueKind.Array
                ? e.EnumerateArray().Select(x => x.ToString()).ToArray() : [];
            return new(root.GetProperty("status").GetString() ?? "invalid", root.TryGetProperty("answer", out var a) ? a.ToString() : "", evidence);
        }
        catch (Exception ex) when (ex is JsonException or KeyNotFoundException) { return new("invalid", text, []); }
    }
}
