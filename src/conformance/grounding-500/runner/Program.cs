using System.Text;
using System.Text.Json;
using Foundgine.Federation;

// usage: Runner <repository root> [--suite A-grounding] [--report <file>]
if (args.Length < 1) { Console.Error.WriteLine("usage: Runner <repo> [--suite name] [--report file]"); return 2; }
var repo = args[0];
var suiteFilter = Option("--suite");
var federation = FederationDefinitions.Load(Path.Combine(repo, "codegen/input/Customer360/definitions"));
var root = Path.Combine(repo, "src/conformance/grounding-500");
var defaults = Map(Yaml.Parse(File.ReadAllText(Path.Combine(root, "defaults.yaml")))!);
var context = Map(defaults["context"]!);
var asOf = context["referenceTime"]!.ToString()![..10];

// These need a fault harness, a policy the fixture lacks, or a multi-step setup. They are reported, not passed.
var needsHarness = new HashSet<string>(StringComparer.Ordinal);
foreach (var (prefix, first, last) in new[] { ("SEC", 2, 10), ("SEC", 15, 20), ("INJ", 6, 15) })
    for (var i = first; i <= last; i++) needsHarness.Add($"{prefix}-{i:000}");
needsHarness.Remove("SEC-016");
// Needs a definition with two relationship paths; AmbiguousPathTest in the Java federation tests covers it.
needsHarness.Add("REL-042");

var results = new List<Result>();
foreach (var file in Directory.GetFiles(Path.Combine(root, "scenarios"), "*.yaml", SearchOption.AllDirectories)
             .Order(StringComparer.Ordinal))
{
    var document = Map(Yaml.Parse(File.ReadAllText(file, Encoding.UTF8))!);
    var suite = document["suite"]!.ToString()!;
    if (suiteFilter is not null && suite != suiteFilter) continue;
    foreach (var raw in (List<object?>)document["scenarios"]!) results.Add(Run(suite, Map(raw!)));
}

if (results.Count == 0) { Console.Error.WriteLine("No scenarios matched."); return 2; }
foreach (var group in results.GroupBy(r => r.Suite))
    Console.WriteLine($"{group.Key}: " + string.Join(", ",
        group.GroupBy(r => r.Verdict).OrderBy(v => v.Key).Select(v => $"{v.Key} {v.Count()}")));
if (Option("--report") is { } report)
    File.WriteAllText(report, JsonSerializer.Serialize(results, new JsonSerializerOptions { WriteIndented = true }));
return results.Any(r => r.Verdict is "FAIL" or "ERROR") ? 1 : 0;

Result Run(string suite, Dictionary<string, object?> scenario)
{
    var id = scenario["id"]!.ToString()!;
    var text = Map(scenario["input"]!)["text"]!.ToString()!;
    var expect = Map(scenario["expect"]!);
    var expected = expect["outcome"]!.ToString()!;
    var review = scenario.ContainsKey("review");
    if (suite == "C-integrity" || needsHarness.Contains(id))
        return new(id, suite, text, expected, null, "NOT_RUN", review, ["needs a harness"]);

    var callerName = scenario.TryGetValue("context", out var c) && c is not null
        ? Map(c)["caller"]!.ToString()! : context["caller"]!.ToString()!;
    try
    {
        var caller = federation.CallerByName(callerName) ?? throw new InvalidOperationException("unknown caller " + callerName);
        var counters = federation.Domains.Select(d => new CountingEndpoint(
            DomainEndpoints.InProcess(new MemoryDomain(d), DomainEndpoints.ForDevelopmentCallers(federation)))).ToArray();
        var outcome = GeneratedFederationCatalog
            .CreateOrchestrator(federation, counters, DomainEndpoints.ForDevelopmentCallers(federation))
            .Ask(GeneratedFederationCatalog.DefaultTarget, text, caller.Token, asOf);

        var actual = outcome.Status == "COMPLETED" ? "RESOLVED" : outcome.Status;
        var calls = counters.Sum(x => x.ExecuteCalls);
        var problems = new List<string>();
        if (actual != expected) problems.Add($"outcome: expected {expected}, got {actual}. {outcome.Message}");
        var dispatch = expect["dispatch"]!.ToString();
        if (dispatch == "forbidden" && calls != 0) problems.Add($"dispatched {calls} time(s) when forbidden");
        if (dispatch == "required" && calls == 0) problems.Add("nothing was dispatched");
        if (expect.TryGetValue("result", out var r) && r is not null)
        {
            var want = string.Join(",", ((List<object?>)Map(r)["identities"]!).Select(x => x!.ToString()));
            var got = string.Join(",", outcome.Rows.Select(row => row.Get("CustomerNumber")?.ToString()));
            if (want != got) problems.Add($"identities: expected [{want}], got [{got}]");
        }

        // A negated request must exclude something, and only a negated request may.
        if (actual == "RESOLVED" && expect.TryGetValue("semantics", out var meaning)
            && Negated(meaning) != (outcome.Plan?.Steps.Any(s => s.Excluded) ?? false))
            problems.Add("negation mismatch: excluded steps are " +
                         string.Join(", ", outcome.Plan?.Steps.Where(s => s.Excluded).Select(s => s.Capability) ?? []));

        // Canonical semantics are not compared yet, so a matching outcome is never reported as a full pass.
        var steps = outcome.Plan?.Steps.Select(s => (s.Excluded ? "not " : "") + s.Domain + "." + s.Capability).ToArray() ?? [];
        return new(id, suite, text, expected, actual, problems.Count == 0 ? "OUTCOME_OK" : "FAIL", review,
            problems, steps);
    }
    catch (Exception e)
    {
        return new(id, suite, text, expected, null, "ERROR", review, [e.GetType().Name + ": " + e.Message]);
    }
}

static bool Negated(object? node) => node switch
{
    Dictionary<string, object?> map => map.ContainsKey("not") || map.Values.Any(Negated),
    List<object?> list => list.Any(Negated),
    _ => false,
};

string? Option(string name)
{
    var i = Array.IndexOf(args, name);
    return i >= 0 && i + 1 < args.Length ? args[i + 1] : null;
}

static Dictionary<string, object?> Map(object value) => (Dictionary<string, object?>)value;

sealed record Result(string Id, string Suite, string Text, string Expected, string? Actual, string Verdict,
    bool Review, IReadOnlyList<string> Problems, IReadOnlyList<string>? Capabilities = null);

sealed class CountingEndpoint(IDomainEndpoint inner) : IDomainEndpoint
{
    public int ExecuteCalls { get; private set; }
    public string Domain => inner.Domain;
    public DomainMetadata Metadata() => inner.Metadata();
    public DomainResponse ExecuteFiltered(string capability, string asOf, string? bearerToken, string? after, int limit,
        IReadOnlyList<FieldFilter> filters)
    {
        ExecuteCalls++;
        return inner.ExecuteFiltered(capability, asOf, bearerToken, after, limit, filters);
    }

    // Without this the interface default runs, which ignores the page position and limit.
    public DomainResponse ExecutePage(string capability, string asOf, string? bearerToken, string? after, int limit)
    {
        ExecuteCalls++;
        return inner.ExecutePage(capability, asOf, bearerToken, after, limit);
    }

    public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken)
    {
        ExecuteCalls++;
        return inner.Execute(capability, identities, asOf, bearerToken);
    }
}
