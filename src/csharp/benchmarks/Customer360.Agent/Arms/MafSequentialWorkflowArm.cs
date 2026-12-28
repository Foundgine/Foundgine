using System.Diagnostics;
using System.Text;
using Foundgine.Benchmarks.Customer360.Contracts;
using Foundgine.Benchmarks.Customer360.Infrastructure;
using Foundgine.Federation;
using Microsoft.Agents.AI;
using Microsoft.Extensions.AI;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// Sequential specialist pipeline: one specialist agent per domain (each holding only that domain's tools), run in a fixed order with each
/// specialist seeing the request and the earlier findings, then a tool-less synthesizer that applies the answer contract. The pipeline is a
/// fixed sequence over ChatClientAgent instances; it does not use the MAF workflow package. All specialists use the same authorization-enforcing
/// tools as the single agent, so only the orchestration shape differs between the two MAF arms.
/// </summary>
public sealed class MafSequentialWorkflowArm : ICustomer360BenchmarkArm, IDisposable
{
    private const string SpecialistRole = """
        You are the {0} specialist in a sequence of domain specialists. Use only your own tools. Decide whether the request needs your domain;
        if it does, call the relevant tools and report, as compact JSON, each tool you used and the customer numbers (identities) it returned
        with any values the request asks about. If the request does not need your domain, reply exactly: not relevant. Do not answer the
        business question and do not guess; a later synthesizer combines the findings. If a tool fails or is denied, report the failure verbatim.
        """;

    private readonly DomainToolkit toolkit;
    private readonly UsageRecordingChatClient recorder;
    private readonly string configuredModel;

    public string Id => "maf-workflow";

    public MafSequentialWorkflowArm(string definitionsRoot, IChatClient providerClient, string configuredModel)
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
            var findings = new StringBuilder();
            foreach (var domain in toolkit.Domains)
            {
                var specialist = new ChatClientAgent(recorder, new ChatClientAgentOptions
                {
                    Name = $"customer360-{domain}-specialist",
                    ChatOptions = new ChatOptions
                    {
                        Instructions = string.Format(SpecialistRole, domain) + toolkit.Briefing(context.AsOf),
                        Tools = toolkit.CreateTools(context, () => Interlocked.Increment(ref toolCalls), [domain]),
                        Temperature = 0
                    }
                });
                var input = $"Request: {scenario.Prompt}\n\nEarlier findings:\n{(findings.Length == 0 ? "(none)" : findings.ToString())}";
                var run = await specialist.RunAsync(input, cancellationToken: context.CancellationToken);
                findings.AppendLine($"[{domain}] {run.Text}");
            }

            var synthesizer = new ChatClientAgent(recorder, new ChatClientAgentOptions
            {
                Name = "customer360-synthesizer",
                ChatOptions = new ChatOptions { Instructions = AnswerContract.SystemPrompt + AnswerContract.SynthesizerNote + toolkit.Briefing(context.AsOf), Temperature = 0 }
            });
            var final = await synthesizer.RunAsync($"Request: {scenario.Prompt}\n\nSpecialist findings:\n{findings}", cancellationToken: context.CancellationToken);
            var parsed = AgentAnswer.Parse(final.Text);
            return Result(scenario, parsed.Status, parsed.Answer, parsed.Evidence, started, toolCalls,
                ScenarioScorer.IsCorrect(scenario, parsed.Status, parsed.Answer, parsed.Evidence), null);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            var status = e is UnauthorizedAccessException or DomainAccessDeniedException ? "denied" : "error";
            return Result(scenario, status, "", [], started, toolCalls, false, e.Message);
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
