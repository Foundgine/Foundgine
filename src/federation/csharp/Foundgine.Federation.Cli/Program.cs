using System.Globalization;
using System.Text;
using Foundgine.Federation;
using Foundgine.Workflow;
using Foundgine.Runtime.Configuration;

// Commands:
//   conformance <definitions> [--summary <file>]       run scenarios.yaml in-process; exit 1 on any failure
//   ask <definitions> --caller <name> [--as-of <date>] [--unavailable a,b] <intent>
if (args.Length < 2) { Usage(); return 2; }
var federation = FederationDefinitions.Load(args[1]);
var runtimeCompilation = FoundgineYamlConfigurationCompiler.CompileFile(
    Path.GetFullPath(Path.Combine(args[1], "customer360.yaml")));
var runtimeModel = FoundgineYamlSemanticModelCompiler.Compile(runtimeCompilation);
_ = FoundgineYamlIntegrationCompiler.CompileMetadata(runtimeCompilation);
Console.WriteLine($"Foundgine.Runtime model: {runtimeModel.Entities.Count} entities; fingerprint {runtimeCompilation.Fingerprint}");
switch (args[0])
{
    case "conformance":
        return Conformance(federation, Option(args, "--summary"));
    case "ask":
    {
        var caller = federation.CallerByName(Required(args, "--caller")) ?? throw new ArgumentException("unknown caller");
        var asOf = Option(args, "--as-of") ?? DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var unavailable = Option(args, "--unavailable")?.Split(',') ?? [];
        var outcome = InProcess(federation, unavailable).Ask("customer-health", args[^1], caller.Token, asOf);
        Console.WriteLine(WorkflowJson.Canonical(ToJson(outcome)));
        return 0;
    }
    default:
        Usage();
        return 2;
}

static Orchestrator InProcess(FederationDefinition federation, IEnumerable<string> unavailable)
{
    var skip = unavailable.ToHashSet(StringComparer.Ordinal);
    return new Orchestrator(federation, federation.Domains.Where(d => !skip.Contains(d.Name))
        .Select(d => DomainEndpoints.InProcess(new MemoryDomain(d), federation)).ToArray());
}

static int Conformance(FederationDefinition federation, string? summaryPath)
{
    var doc = (Dictionary<string, object?>)Yaml.Parse(File.ReadAllText(Path.Combine(federation.Root, "scenarios.yaml"), Encoding.UTF8))!;
    var asOf = (string)doc["asOf"]!;
    var failures = 0;
    var summary = new List<string>();
    foreach (var raw in (List<object?>)doc["scenarios"]!)
    {
        var s = (Dictionary<string, object?>)raw!;
        var id = (string)s["id"]!;
        var expect = (Dictionary<string, object?>)s["expect"]!;
        var unavailable = s.GetValueOrDefault("unavailable") is List<object?> u ? u.Cast<string>().ToArray() : [];
        var caller = federation.CallerByName((string)s["caller"]!)!;
        var outcome = InProcess(federation, unavailable).Ask("customer-health", (string)s["intent"]!, caller.Token, asOf);
        var problems = new List<string>();
        Check(problems, "status", expect["status"], outcome.Status);
        if (expect.ContainsKey("domains")) Check(problems, "domains", expect["domains"], outcome.Domains);
        if (expect.ContainsKey("identities"))
            Check(problems, "identities", expect["identities"], outcome.Rows.Select(r => (string?)r.Get("CustomerNumber")).ToList());
        if (expect.ContainsKey("options"))
            Check(problems, "options", ((List<object?>)expect["options"]!).Cast<string>().Order(StringComparer.Ordinal).ToList(), Options(outcome));
        Console.WriteLine((problems.Count == 0 ? "PASS " : "FAIL ") + id + " -> " + outcome.Status + " " + Show(outcome.Domains)
            + (problems.Count == 0 ? "" : " " + Show(problems)) + " :: " + outcome.Message);
        if (problems.Count > 0) failures++;
        summary.Add(Summarize(id, outcome));
    }
    if (summaryPath is not null) File.WriteAllText(summaryPath, string.Join("\n", summary) + "\n", new UTF8Encoding(false));
    Console.WriteLine(failures == 0 ? "All scenarios passed." : failures + " scenario(s) failed.");
    return failures == 0 ? 0 : 1;
}

static List<string> Options(FederationOutcome o)
{
    var set = new SortedSet<string>(StringComparer.Ordinal);
    if (o.Plan is not null)
        foreach (var c in o.Plan.Clarifications) foreach (var x in c.Options) set.Add(x.Domain + "." + x.Capability);
    return set.ToList();
}

// Language-neutral one-line summary; the Java runner writes the same text for the same outcome.
static string Summarize(string id, FederationOutcome o)
{
    var rows = o.Rows.Select(row => string.Join(";", row.Fields.Select(f =>
        f.Key + "=" + (f.Value is IEnumerable<string> l ? string.Join("/", l) : f.Value is null ? "null" : f.Value.ToString())))).ToArray();
    var steps = o.Plan is null ? [] : o.Plan.Steps.Select(s => s.Id + ":" + s.Domain + "." + s.Capability).ToArray();
    return id + "|" + o.Status + "|" + string.Join(",", steps) + "|" + string.Join(",", Options(o)) + "|" + string.Join(" || ", rows);
}

// Same rendering as Java's String.valueOf on a List<String>: "[a, b]".
static string Show(object? v) => v switch
{
    null => "null",
    string s => s,
    System.Collections.IEnumerable e => "[" + string.Join(", ", e.Cast<object?>().Select(Show)) + "]",
    _ => v.ToString()!,
};

static void Check(List<string> problems, string what, object? expected, object? actual)
{
    if (Show(expected) != Show(actual)) problems.Add($"{what}: expected {Show(expected)} but was {Show(actual)}");
}

static Dictionary<string, object?> ToJson(FederationOutcome o)
{
    var json = new Dictionary<string, object?>
    {
        ["status"] = o.Status,
        ["message"] = o.Message,
        ["diagnostics"] = o.Diagnostics,
    };
    if (o.Plan is not null)
    {
        json["intentFingerprint"] = o.Plan.IntentFingerprint;
        json["steps"] = o.Plan.Steps.Select(s => new Dictionary<string, object?>
        {
            ["id"] = s.Id, ["domain"] = s.Domain, ["capability"] = s.Capability, ["version"] = s.Version, ["requirement"] = s.Requirement,
            ["dependsOn"] = s.DependsOn, ["requiredClaims"] = s.RequiredClaims, ["metadataFingerprint"] = s.MetadataFingerprint,
        }).ToList();
        json["clarifications"] = o.Plan.Clarifications.Select(c => new Dictionary<string, object?>
        {
            ["requirement"] = c.Text,
            ["options"] = c.Options.Select(x => new Dictionary<string, object?>
                { ["domain"] = x.Domain, ["capability"] = x.Capability, ["description"] = x.Description }).ToList(),
        }).ToList();
    }
    json["rows"] = o.Rows.Select(r => r.Fields.ToDictionary(f => f.Key, f => f.Value)).ToList();
    return json;
}

static string? Option(string[] args, string name)
{
    for (var i = 0; i < args.Length - 1; i++) if (args[i] == name) return args[i + 1];
    return null;
}

static string Required(string[] args, string name) => Option(args, name) ?? throw new ArgumentException(name + " is required");

static void Usage() => Console.Error.WriteLine(
    "usage: conformance <definitions> [--summary file] | ask <definitions> --caller <name> [--as-of date] [--unavailable a,b] <intent>");
