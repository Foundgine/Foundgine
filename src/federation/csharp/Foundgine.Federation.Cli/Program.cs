using System.Globalization;
using System.Text;
using Foundgine.Federation;
using Foundgine.Workflow;
using Microsoft.AspNetCore.Hosting;

// Commands:
//   conformance <definitions> [--summary <file>]       run Scenarios.yml in-process; exit 1 on any failure
//   ask <definitions> --caller <name> [--workflow <name>] [--as-of <date>] [--unavailable a,b] <intent>   (default: the first workflow)
//   ask-http <definitions> --caller <name> [--as-of <date>] <intent>
//   serve <definitions> --domain <name> [--port <port>] [--jwt-issuer <iss> --jwt-audience <aud> --jwks-uri <url>]
//     Without the --jwt-* options (or FEDERATION_JWT_ISSUER / FEDERATION_JWT_AUDIENCE / FEDERATION_JWKS_URI) the domain
//     accepts only the static development tokens from dev-callers.yaml. Real deployments pass the JWT options.
if (args.Length < 2) { Usage(); return 2; }
var federation = FederationDefinitions.Load(args[1]);
var runtimePlan = federation.RuntimePlan;
Console.WriteLine($"Foundgine.Runtime federation: {runtimePlan.Federation.Domains.Count} domains, " +
    $"{runtimePlan.Federation.Identities.Count} identities, {runtimePlan.Federation.Relationships.Count} relationships, " +
    $"{runtimePlan.Federation.Workflows.Count} workflows; fingerprint {runtimePlan.ConfigurationFingerprint}");
switch (args[0])
{
    case "conformance":
        return Conformance(federation, Option(args, "--summary"));
    case "ask-http":
    {
        var caller = federation.CallerByName(Required(args, "--caller")) ?? throw new ArgumentException("unknown caller");
        var asOf = Option(args, "--as-of") ?? DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        using var clients = new HttpEndpointSet(federation);
        var outcome = GeneratedFederationCatalog.CreateOrchestrator(federation, clients.Endpoints, DomainEndpoints.ForDevelopmentCallers(federation))
            .Ask(Option(args, "--workflow") ?? GeneratedFederationCatalog.DefaultTarget, args[^1], caller.Token, asOf,
            int.TryParse(Option(args, "--limit"), out var httpSize) ? httpSize : null, Option(args, "--cursor"));
        Console.WriteLine(WorkflowJson.Canonical(ToJson(outcome)));
        return outcome.Status == "COMPLETED" ? 0 : 1;
    }
    case "serve":
        await ServeDomain(federation, Required(args, "--domain"), int.TryParse(Option(args, "--port"), out var port) ? port : 0, CallerResolver(federation, args));
        return 0;
    case "ask":
    {
        var caller = federation.CallerByName(Required(args, "--caller")) ?? throw new ArgumentException("unknown caller");
        var asOf = Option(args, "--as-of") ?? DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var unavailable = Option(args, "--unavailable")?.Split(',') ?? [];
        var outcome = InProcess(federation, unavailable).Ask(Option(args, "--workflow") ?? GeneratedFederationCatalog.DefaultTarget, args[^1], caller.Token, asOf,
            int.TryParse(Option(args, "--limit"), out var size) ? size : null, Option(args, "--cursor"));
        Console.WriteLine(WorkflowJson.Canonical(ToJson(outcome)));
        return outcome.Status == "COMPLETED" ? 0 : 1;
    }
    default:
        Usage();
        return 2;
}

static ICallerClaimsResolver CallerResolver(FederationDefinition federation, string[] args)
{
    var issuer = Option(args, "--jwt-issuer") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_ISSUER");
    var audience = Option(args, "--jwt-audience") ?? Environment.GetEnvironmentVariable("FEDERATION_JWT_AUDIENCE");
    var jwks = Option(args, "--jwks-uri") ?? Environment.GetEnvironmentVariable("FEDERATION_JWKS_URI");
    if (issuer is null && audience is null && jwks is null)
    {
        Console.WriteLine("WARNING: no JWT settings; accepting only the static development tokens.");
        return DomainEndpoints.ForDevelopmentCallers(federation);
    }
    if (issuer is null || audience is null || jwks is null)
        throw new ArgumentException("--jwt-issuer, --jwt-audience and --jwks-uri must be given together.");
    Console.WriteLine($"Validating RS256 JWTs from {issuer} for audience {audience}.");
    return new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = issuer, Audience = audience, JwksUri = jwks });
}

static async Task ServeDomain(FederationDefinition federation, string domainName, int port, ICallerClaimsResolver callerResolver)
{
    var domain = federation.Domain(domainName) ?? throw new ArgumentException("unknown domain " + domainName);
    if (domain.Host != "csharp") throw new ArgumentException(domainName + " is not assigned to the C# host");
    if (port == 0) port = new Uri(domain.Endpoint).Port;   // enterprise.yaml domains[].endpoint
    var builder = Microsoft.AspNetCore.Builder.WebApplication.CreateBuilder();
    builder.WebHost.UseUrls($"http://*:{port}");
    var app = builder.Build();
    app.MapFederationDomain(new MemoryDomain(domain), new TenantAdmissionResolver(callerResolver, federation.AdmitsTenant));
    Console.WriteLine($"Federation domain {domainName} listening on port {port} (IPv4 and IPv6)");
    await app.RunAsync();
}

static Orchestrator InProcess(FederationDefinition federation, IEnumerable<string> unavailable)
{
    return GeneratedFederationCatalog.CreateOrchestrator(federation, unavailable);
}

static int Conformance(FederationDefinition federation, string? summaryPath)
{
    var doc = (Dictionary<string, object?>)Yaml.Parse(File.ReadAllText(Path.Combine(federation.Root, "Scenarios.yml"), Encoding.UTF8))!;
    var asOf = (string)doc["asOf"]!;
    // Scenarios.yml names what is specific to this federation: the row's identity field and the boundary probe.
    var identityField = (string)doc["identityField"]!;
    var boundary = (Dictionary<string, object?>)doc["boundary"]!;
    var guarded = (string)boundary["domain"]!;
    var probe = (string)boundary["intent"]!;
    var failures = 0;
    var summary = new List<string>();
    foreach (var raw in (List<object?>)doc["scenarios"]!)
    {
        var s = (Dictionary<string, object?>)raw!;
        var id = (string)s["id"]!;
        var expect = (Dictionary<string, object?>)s["expect"]!;
        var unavailable = s.GetValueOrDefault("unavailable") is List<object?> u ? u.Cast<string>().ToArray() : [];
        var caller = federation.CallerByName((string)s["caller"]!)!;
        var outcome = InProcess(federation, unavailable).Ask(s.GetValueOrDefault("workflow") as string ?? GeneratedFederationCatalog.DefaultTarget, (string)s["intent"]!, caller.Token, asOf);
        var problems = new List<string>();
        Check(problems, "status", expect["status"], outcome.Status);
        if (expect.ContainsKey("domains")) // the outcome lists domains alphabetically; the YAML may list them in any order
            Check(problems, "domains", ((List<object?>)expect["domains"]!).Cast<string>().Order(StringComparer.Ordinal).ToList(), outcome.Domains);
        if (expect.ContainsKey("identities"))
            Check(problems, "identities", expect["identities"], outcome.Rows.Select(r => (string?)r.Get(identityField)).ToList());
        if (expect.ContainsKey("unrecognised"))
            Check(problems, "unrecognised", expect["unrecognised"], Unrecognised(outcome));
        if (expect.ContainsKey("options"))
            Check(problems, "options", ((List<object?>)expect["options"]!).Cast<string>().Order(StringComparer.Ordinal).ToList(), Options(outcome));
        Console.WriteLine((problems.Count == 0 ? "PASS " : "FAIL ") + id + " -> " + outcome.Status + " " + Show(outcome.Domains)
            + (problems.Count == 0 ? "" : " " + Show(problems)) + " :: " + outcome.Message);
        if (problems.Count > 0) failures++;
        summary.Add(Summarize(id, outcome));
    }
    // Prove the guarded domain independently rejects a token even when the orchestrator preflight accepts it.
    var allClaims = new HashSet<string>(federation.Callers.SelectMany(c => c.Claims), StringComparer.Ordinal);
    var endpoints = federation.Domains.Select(d => DomainEndpoints.InProcess(new MemoryDomain(d),
        d.Name == guarded ? new StaticClaimsResolver(new HashSet<string>(StringComparer.Ordinal)) : DomainEndpoints.ForDevelopmentCallers(federation))).ToArray();
    var analyst = federation.CallerByName((string)boundary["caller"]!)!;
    var boundaryOutcome = GeneratedFederationCatalog.CreateOrchestrator(federation, endpoints, new StaticClaimsResolver(allClaims))
        .Ask(GeneratedFederationCatalog.WorkflowName, probe, analyst.Token, asOf);
    if (boundaryOutcome.Status != "DENIED")
    {
        failures++;
        Console.WriteLine("FAIL independent-domain-authorization -> expected DENIED but was " + boundaryOutcome.Status);
    }
    else Console.WriteLine("PASS independent-domain-authorization -> " + guarded + " rejected the caller at its own boundary");

    // Authorization is a federation-wide preflight: no domain may execute until every planned step is authorized.
    var executionCounters = new List<CountingEndpoint>();
    foreach (var domain in federation.Domains)
    {
        var inner = DomainEndpoints.InProcess(new MemoryDomain(domain), DomainEndpoints.ForDevelopmentCallers(federation));
        executionCounters.Add(new CountingEndpoint(inner));
    }
    var preflightOutcome = new Orchestrator(federation, executionCounters, new StaticClaimsResolver(new HashSet<string>(StringComparer.Ordinal)))
        .Ask(GeneratedFederationCatalog.WorkflowName, probe, analyst.Token, asOf);
    if (preflightOutcome.Status != "DENIED" || preflightOutcome.Plan is null || !preflightOutcome.Plan.Planned || executionCounters.Sum(x => x.ExecuteCalls) != 0)
    {
        failures++;
        Console.WriteLine($"FAIL authorization-preflight-before-execution -> status {preflightOutcome.Status}, executions {executionCounters.Sum(x => x.ExecuteCalls)}");
    }
    else Console.WriteLine("PASS authorization-preflight-before-execution -> denied before any domain execution");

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
    var steps = o.Plan is null ? [] : o.Plan.Steps.Select(s => s.Id + ":" + (s.Excluded ? "not " : s.Alternative ? "or " : "") + s.Domain + "." + s.Capability).ToArray();
    var gaps = Unrecognised(o);
    return id + "|" + o.Status + "|" + string.Join(",", steps) + "|" + string.Join(",", Options(o)) + "|" + string.Join(" || ", rows)
        + (gaps.Count == 0 ? "" : "|unrecognised " + string.Join(",", gaps));
}

static List<string> Unrecognised(FederationOutcome o) =>
    o.Coverage.SelectMany(c => c.Unrecognised.Select(x => c.Domain + ":" + x)).ToList();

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
    if (o.NextCursor is not null) json["nextCursor"] = o.NextCursor;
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
    // "recognised" is null for a domain with no register: it cannot tell unknown from none.
    json["coverage"] = o.Coverage.Select(c => new Dictionary<string, object?>
        { ["domain"] = c.Domain, ["asked"] = c.Asked, ["recognised"] = c.Recognised, ["unrecognised"] = c.Unrecognised }).ToList();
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
    "usage: conformance <definitions> [--summary file] | ask|ask-http <definitions> --caller <name> [--workflow name] [--as-of date] <intent> | serve <definitions> --domain <name> [--port port]");

sealed class StaticClaimsResolver(IReadOnlySet<string> claims) : ICallerClaimsResolver
{
    public IReadOnlySet<string> ResolveClaims(string? bearerToken) => claims;
}

sealed class HttpEndpointSet : IDisposable
{
    public IReadOnlyList<IDomainEndpoint> Endpoints { get; }
    public HttpEndpointSet(FederationDefinition federation) => Endpoints = federation.Domains.Select(d => (IDomainEndpoint)new HttpDomainEndpoint(d.Name, new Uri(d.Endpoint))).ToArray();
    public void Dispose() { foreach (var endpoint in Endpoints.OfType<IDisposable>()) endpoint.Dispose(); }
}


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
    public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken)
    {
        ExecuteCalls++;
        return inner.Execute(capability, identities, asOf, bearerToken);
    }
}
