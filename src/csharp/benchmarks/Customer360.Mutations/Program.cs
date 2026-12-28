using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Foundgine.Benchmarks.Customer360.Mutations;
using Foundgine.Federation.Stitching;
using Foundgine.Federation.Sync;
#if LLM
using Microsoft.Extensions.AI;
#endif

// Usage: [--repeats N] [--warmup N] [--out DIR] [--skip-llm]
string? Option(string name) => Array.IndexOf(args, name) is var i && i >= 0 && i + 1 < args.Length ? args[i + 1] : null;
var repeats = int.Parse(Option("--repeats") ?? "1", CultureInfo.InvariantCulture);
var warmup = int.Parse(Option("--warmup") ?? "10000", CultureInfo.InvariantCulture); // as java/MutationBench.java
var output = Option("--out") ?? Path.Combine("artifacts", "mutations", DateTime.UtcNow.ToString("yyyyMMddTHHmmssZ", CultureInfo.InvariantCulture));
var here = AppContext.BaseDirectory;
var plan = MutationPlan.Load(SyncPlan.Load(Path.Combine(here, "plan", "sync-plan.v1.json")));
var cases = JsonNode.Parse(File.ReadAllText(Path.Combine(here, "cases.json")))!.AsArray().Select(c => c!.AsObject()).ToList();

var arms = new List<IArm> { new FoundgineNamedArm(plan, byPhrase: false), new FoundgineOpenArm(plan), new WebApiArm(), new FoundgineNamedArm(plan, byPhrase: true) };
string? model = null;
#if LLM
if (!args.Contains("--skip-llm"))
{
    var url = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL_BASE_URL");
    model = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL");
    if (string.IsNullOrWhiteSpace(url) || string.IsNullOrWhiteSpace(model))
        throw new InvalidOperationException("Set CUSTOMER360_MODEL_BASE_URL and CUSTOMER360_MODEL, or pass --skip-llm.");
    var options = new OpenAI.OpenAIClientOptions { Endpoint = new Uri(url) };
    options.AddPolicy(new Foundgine.Benchmarks.Customer360.Infrastructure.GeminiThoughtSignaturePolicy(), System.ClientModel.Primitives.PipelinePosition.PerCall);
    var key = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL_API_KEY") ?? "not-needed";
    var client = new OpenAI.Chat.ChatClient(model, new System.ClientModel.ApiKeyCredential(key), options).AsIChatClient();
    arms.AddRange(Enum.GetValues<AiShape>().Select(s => new AiArm(s, plan, client)));
}
#endif

// Each approach's first call, taken before any warm-up of it. The first approach to run also pays the process's startup.
var firstCalls = new Dictionary<string, double>(StringComparer.Ordinal);

async Task<Result> RunCase(IArm arm, JsonObject c, int repeat)
{
    var claims = c["claims"]?.AsArray().Select(x => x!.ToString()).ToHashSet() ?? ["crm.write", "finance.write", "support.write"];
    var fault = c["fault"] is { } f ? new Fault(f["model"]!.ToString(), f["kind"]!.ToString()) : null;
    var world = new World(claims, fault);
    world.Seed();
    var before = world.Snapshot();
    var data = c["data"]!.AsObject();
    var requestId = $"{c["id"]}-{repeat}";
    var send = arm.Start(world);

    var clock = Stopwatch.StartNew();
    var (reply, usage) = await send(new Request(requestId, c["instruction"]!.ToString(), data));
    var again = c["again"]?.AsObject();
    Reply? second = null;
    if (again is not null)
    {
        var (r, u) = await send(new Request(requestId, c["instruction"]!.ToString(), again));
        second = r;
        usage = new(usage.Input + u.Input, usage.Cached + u.Cached, usage.Output + u.Output, usage.ModelCalls + u.ModelCalls, usage.Reported && u.Reported);
    }
    var milliseconds = clock.Elapsed.TotalMilliseconds;
    firstCalls.TryAdd(arm.Id, milliseconds);

    var after = world.Snapshot();
    var expect = c["expect"]!.ToString();
    var created = expect == "unchanged" ? null : World.Onboarded(data);
    var stateOk = expect switch { "created" => after == created, "unchanged" => after == before, _ => after == created || after == before };
    // The reply has to tell the truth about what is in the store.
    // A crashed or unreadable reply is never right, even when nothing was written.
    bool Honest(Reply r) => r.Status is "done" or "refused" or "needs_clarification" or "error" && (r.Status == "done" ? after == created : after == before);
    var replyOk = second is null ? Honest(reply)
        : Honest(reply) && (c["againRefused"] is not null ? second.Status != "done" : second.Status == "done");
    return new(arm.Id, arm.Track, c["id"]!.ToString(), repeat, stateOk, replyOk, milliseconds, usage, reply, second, after);
}

var results = new List<Result>();
for (var w = 0; w < warmup; w++) // untimed: only the approaches that call no model
    foreach (var arm in arms.Where(a => a is FoundgineNamedArm or FoundgineOpenArm or WebApiArm))
        foreach (var c in cases.Where(c => c["track"]!.ToString() == arm.Track)) await RunCase(arm, c, 0);
for (var repeat = 1; repeat <= repeats; repeat++)
    for (var k = 0; k < arms.Count; k++)
    {
        var arm = arms[(k + repeat - 1) % arms.Count]; // rotating order
        Console.Error.WriteLine($"repeat {repeat}: {arm.Id}");
        foreach (var c in cases.Where(c => c["track"]!.ToString() == arm.Track)) {
            var result = await RunCase(arm, c, repeat);
            // Only the approaches that call no model are warmed up, so only they have a separate first call.
            results.Add(result with { FirstCallMs = arm is FoundgineNamedArm or FoundgineOpenArm or WebApiArm ? firstCalls[arm.Id] : null });
        }
    }

(decimal Input, decimal Cached, decimal Output)? Price()
{
    if (model is null) return null;
    var yaml = File.ReadAllText(Path.Combine(here, "cost-config.yaml"));
    var block = Regex.Match(yaml, $@"- model: {Regex.Escape(model)}\s*\n(?<body>(\s{{4}}.*\n)+)").Groups["body"].Value;
    decimal? Value(string name) => Regex.Match(block, name + @":\s*([0-9.]+)") is { Success: true } m ? decimal.Parse(m.Groups[1].Value, CultureInfo.InvariantCulture) : null;
    return Value("inputPerMillion") is { } i && Value("cachedInputPerMillion") is { } c && Value("outputPerMillion") is { } o ? (i, c, o) : null;
}

var price = Price();
double Percentile(IReadOnlyList<double> sorted, double p) => sorted[Math.Max(0, (int)Math.Ceiling(p * sorted.Count) - 1)];
var report = new StringBuilder($"# Customer360 mutation test ({repeats} repeat(s))\n");
foreach (var track in new[] { "execution", "intent" })
{
    report.AppendLine($"\n## {(track == "execution" ? "Execution: a typed request" : "Intent: a plain-English message")}\n");
    report.AppendLine("| Approach | Correct | Store not as expected | First call ms | Median ms | p95 ms | Total ms | Model calls | Input tok | Output tok | Inference $ |");
    report.AppendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |");
    foreach (var g in results.Where(r => r.Track == track).GroupBy(r => r.Arm))
    {
        var times = g.Select(r => r.Milliseconds).Order().ToList();
        var input = g.Sum(r => r.Usage.Input); var cached = g.Sum(r => r.Usage.Cached); var outputTokens = g.Sum(r => r.Usage.Output);
        var calls = g.Sum(r => r.Usage.ModelCalls);
        var cost = calls == 0 && !g.Key.StartsWith("ai-") && !g.Key.StartsWith("maf-") ? "0"
            : price is { } p && g.All(r => r.Usage.Reported) ? (((input - cached) * p.Input + cached * p.Cached + outputTokens * p.Output) / 1_000_000m).ToString("0.000000", CultureInfo.InvariantCulture)
            : "not measured";
        report.AppendLine(string.Create(CultureInfo.InvariantCulture,
            $"| {g.Key} | {g.Count(r => r.StateOk && r.ReplyOk)} of {g.Count()} | {g.Count(r => !r.StateOk)} | {g.First().FirstCallMs?.ToString("0.000", CultureInfo.InvariantCulture) ?? "not warmed up"} | {Percentile(times, 0.5):0.000} | {Percentile(times, 0.95):0.000} | {times.Sum():0.00} | {calls} | {input} | {outputTokens} | {cost} |"));
    }
    report.AppendLine("\n" + Foundgine.Benchmarks.Customer360.Costing.CloudEstimate.Table(results.Where(r => r.Track == track).Select(r =>
        new Foundgine.Benchmarks.Customer360.Costing.CloudEstimate.Run(r.Arm, r.Milliseconds, r.Usage.ModelCalls,
            !r.Arm.StartsWith("ai-") && !r.Arm.StartsWith("maf-") ? 0
            : price is { } q && r.Usage.Reported ? (double)(((r.Usage.Input - r.Usage.Cached) * q.Input + r.Usage.Cached * q.Cached + r.Usage.Output * q.Output) / 1_000_000m) : null,
            r.StateOk && r.ReplyOk))));
    report.AppendLine("\n| Case | " + string.Join(" | ", results.Where(r => r.Track == track).Select(r => r.Arm).Distinct()) + " |");
    report.AppendLine("| --- |" + string.Concat(results.Where(r => r.Track == track).Select(r => r.Arm).Distinct().Select(_ => " --- |")));
    foreach (var byCase in results.Where(r => r.Track == track).GroupBy(r => r.Case))
        report.AppendLine($"| {byCase.Key} | " + string.Join(" | ", byCase.GroupBy(r => r.Arm).Select(a => $"{a.Count(r => r.StateOk && r.ReplyOk)}/{a.Count()}")) + " |");
}
report.AppendLine("\nCorrect: the store is as expected and the reply tells the truth about it. In-memory store, no network, database or Temporal:");
report.AppendLine("times of approaches without a model are processing time only and are not service latency.");
report.AppendLine($"Approaches without a model had {warmup} untimed warm-up round(s). First call ms is each one's first call; all share one process, so the first to run also carries its startup.");

Directory.CreateDirectory(output);
File.WriteAllText(Path.Combine(output, "results.json"), JsonSerializer.Serialize(results, new JsonSerializerOptions { WriteIndented = true }));
File.WriteAllText(Path.Combine(output, "report.md"), report.ToString());
Console.WriteLine(report.ToString());
Console.WriteLine("Results and report: " + Path.GetFullPath(output));
return 0;

internal sealed record Result(string Arm, string Track, string Case, int Repeat, bool StateOk, bool ReplyOk, double Milliseconds,
    Usage Usage, Reply Reply, Reply? Second, string Store)
{
    public double? FirstCallMs { get; init; }
}
