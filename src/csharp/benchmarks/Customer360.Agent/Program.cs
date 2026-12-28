using System.Text.Json;
using Microsoft.Extensions.AI;
using Foundgine.Benchmarks.Customer360.Lexical;
using Foundgine.Benchmarks.Customer360.Authorization;
using Foundgine.Benchmarks.Customer360.Arms;
using Foundgine.Benchmarks.Customer360.Contracts;

var projectRoot = AppContext.BaseDirectory;
string FindFile(string name) => new[] { Path.Combine(projectRoot, name), Path.Combine(Environment.CurrentDirectory, "src", "csharp", "benchmarks", "Customer360.Agent", name), Path.Combine(Environment.CurrentDirectory, name) }.FirstOrDefault(File.Exists)
    ?? throw new FileNotFoundException($"Required benchmark definition '{name}' was not found.");

// The arms that call no model: untimed warm-up passes first (CUSTOMER360_WARMUP, default 1), then the timed pass.
// The process's very first call is kept separately, because that is the startup cost a short-lived process pays.
static async Task<List<ScenarioResult>> Measure(ICustomer360BenchmarkArm arm, IReadOnlyList<Scenario> scenarios, ArmExecutionContext context)
{
    var passes = int.TryParse(Environment.GetEnvironmentVariable("CUSTOMER360_WARMUP"), out var n) && n >= 0 ? n : 1;
    double? first = null;
    for (var pass = 0; pass < passes; pass++)
        foreach (var scenario in scenarios)
        {
            var warm = await arm.ExecuteAsync(scenario, context);
            first ??= warm.ElapsedMilliseconds;
        }
    var results = new List<ScenarioResult>();
    foreach (var scenario in scenarios)
    {
        var result = await arm.ExecuteAsync(scenario, context);
        first ??= result.ElapsedMilliseconds;
        results.Add(result with { Category = scenario.Category, FirstCallMilliseconds = first });
    }
    return results;
}

if (args.Contains("--run-foundgine", StringComparer.Ordinal))
{
    var definitionsRoot = Environment.GetEnvironmentVariable("CUSTOMER360_DEFINITIONS_ROOT")
        ?? Path.Combine(Environment.CurrentDirectory, "codegen", "input", "Customer360", "definitions");
    var token = Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_TOKEN");
    var subject = Environment.GetEnvironmentVariable("CUSTOMER360_SUBJECT_ID");
    var tenant = Environment.GetEnvironmentVariable("CUSTOMER360_TENANT_ID");
    var roles = (Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_ROLES") ?? "")
        .Split([' ', ',', ';'], StringSplitOptions.RemoveEmptyEntries)
        .ToHashSet(StringComparer.OrdinalIgnoreCase);
    if (string.IsNullOrWhiteSpace(token) || string.IsNullOrWhiteSpace(subject) || string.IsNullOrWhiteSpace(tenant))
        throw new InvalidOperationException("--run-foundgine requires host-injected CUSTOMER360_CALLER_TOKEN, CUSTOMER360_SUBJECT_ID and CUSTOMER360_TENANT_ID.");

    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var catalog = ScenarioCatalog.Load(FindFile("scenarios.yaml"));
    var scenarios = catalog.ValidateAndBuild();
    var caller = new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity(subject, tenant, roles);
    var context = new ArmExecutionContext(caller, tenant, policy, CancellationToken.None, token,
        Environment.GetEnvironmentVariable("CUSTOMER360_AS_OF") ?? (string.IsNullOrWhiteSpace(catalog.AsOf) ? throw new InvalidOperationException("Set CUSTOMER360_AS_OF or asOf in scenarios.yaml; a moving clock makes overdue results unrepeatable.") : catalog.AsOf));
    using var arm = new FoundgineFederationArm(definitionsRoot);
    var results = await Measure(arm, scenarios, context);
    Console.WriteLine(JsonSerializer.Serialize(new { arm = arm.Id, scenarios = results.Count, results }, new JsonSerializerOptions { WriteIndented = true }));
    return results.All(x => x.Correct) ? 0 : 6;
}

if (args.Contains("--run-web-api", StringComparer.Ordinal))
{
    var definitionsRoot = Environment.GetEnvironmentVariable("CUSTOMER360_DEFINITIONS_ROOT")
        ?? Path.Combine(Environment.CurrentDirectory, "codegen", "input", "Customer360", "definitions");
    var token = Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_TOKEN");
    var subject = Environment.GetEnvironmentVariable("CUSTOMER360_SUBJECT_ID");
    var tenant = Environment.GetEnvironmentVariable("CUSTOMER360_TENANT_ID");
    var roles = (Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_ROLES") ?? "")
        .Split([' ', ',', ';'], StringSplitOptions.RemoveEmptyEntries).ToHashSet(StringComparer.OrdinalIgnoreCase);
    if (string.IsNullOrWhiteSpace(token) || string.IsNullOrWhiteSpace(subject) || string.IsNullOrWhiteSpace(tenant))
        throw new InvalidOperationException("--run-web-api requires host-injected CUSTOMER360_CALLER_TOKEN, CUSTOMER360_SUBJECT_ID and CUSTOMER360_TENANT_ID.");
    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var catalog = ScenarioCatalog.Load(FindFile("scenarios.yaml"));
    var scenarios = catalog.ValidateAndBuild();
    var caller = new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity(subject, tenant, roles);
    var context = new ArmExecutionContext(caller, tenant, policy, CancellationToken.None, token,
        Environment.GetEnvironmentVariable("CUSTOMER360_AS_OF") ?? (string.IsNullOrWhiteSpace(catalog.AsOf) ? throw new InvalidOperationException("Set CUSTOMER360_AS_OF or asOf in scenarios.yaml; a moving clock makes overdue results unrepeatable.") : catalog.AsOf));
    using var arm = new DeterministicWebApiArm(definitionsRoot);
    var results = await Measure(arm, scenarios, context);
    Console.WriteLine(JsonSerializer.Serialize(new { arm = arm.Id, scenarios = results.Count, results }, new JsonSerializerOptions { WriteIndented = true }));
    return results.All(x => x.Correct) ? 0 : 6;
}

var runWorkflow = args.Contains("--run-maf-workflow", StringComparer.Ordinal);
if (args.Contains("--run-maf-agent", StringComparer.Ordinal) || runWorkflow)
{
    var definitionsRoot = Environment.GetEnvironmentVariable("CUSTOMER360_DEFINITIONS_ROOT")
        ?? Path.Combine(Environment.CurrentDirectory, "codegen", "input", "Customer360", "definitions");
    var token = Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_TOKEN");
    var subject = Environment.GetEnvironmentVariable("CUSTOMER360_SUBJECT_ID");
    var tenant = Environment.GetEnvironmentVariable("CUSTOMER360_TENANT_ID");
    var baseUrl = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL_BASE_URL");
    var modelName = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL");
    var apiKey = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL_API_KEY") ?? "not-needed";
    var roles = (Environment.GetEnvironmentVariable("CUSTOMER360_CALLER_ROLES") ?? "")
        .Split([' ', ',', ';'], StringSplitOptions.RemoveEmptyEntries).ToHashSet(StringComparer.OrdinalIgnoreCase);
    if (string.IsNullOrWhiteSpace(token) || string.IsNullOrWhiteSpace(subject) || string.IsNullOrWhiteSpace(tenant))
        throw new InvalidOperationException("--run-maf-agent/--run-maf-workflow require host-injected CUSTOMER360_CALLER_TOKEN, CUSTOMER360_SUBJECT_ID and CUSTOMER360_TENANT_ID.");
    if (string.IsNullOrWhiteSpace(baseUrl) || string.IsNullOrWhiteSpace(modelName))
        throw new InvalidOperationException("The MAF arms require CUSTOMER360_MODEL_BASE_URL (an OpenAI-compatible /v1 base) and CUSTOMER360_MODEL; CUSTOMER360_MODEL_API_KEY if the endpoint needs one.");
    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var catalog = ScenarioCatalog.Load(FindFile("scenarios.yaml"));
    var scenarios = catalog.ValidateAndBuild();
    var caller = new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity(subject, tenant, roles);
    var context = new ArmExecutionContext(caller, tenant, policy, CancellationToken.None, token,
        Environment.GetEnvironmentVariable("CUSTOMER360_AS_OF") ?? (string.IsNullOrWhiteSpace(catalog.AsOf) ? throw new InvalidOperationException("Set CUSTOMER360_AS_OF or asOf in scenarios.yaml.") : catalog.AsOf));
    var clientOptions = new OpenAI.OpenAIClientOptions { Endpoint = new Uri(baseUrl) };
    // Gemini 3 requires its tool-call thought signatures to be echoed back; harmless for other OpenAI-compatible endpoints.
    clientOptions.AddPolicy(new Foundgine.Benchmarks.Customer360.Infrastructure.GeminiThoughtSignaturePolicy(), System.ClientModel.Primitives.PipelinePosition.PerCall);
    var providerClient = new OpenAI.Chat.ChatClient(modelName, new System.ClientModel.ApiKeyCredential(apiKey), clientOptions).AsIChatClient();
    ICustomer360BenchmarkArm arm = runWorkflow
        ? new MafSequentialWorkflowArm(definitionsRoot, providerClient, modelName)
        : new MafSingleAgentArm(definitionsRoot, providerClient, modelName);
    var results = new List<ScenarioResult>();
    try
    {
        foreach (var scenario in scenarios) results.Add((await arm.ExecuteAsync(scenario, context)) with { Category = scenario.Category });
    }
    finally { (arm as IDisposable)?.Dispose(); }
    Console.WriteLine(JsonSerializer.Serialize(new { arm = arm.Id, scenarios = results.Count, results }, new JsonSerializerOptions { WriteIndented = true }));
    return results.All(x => x.Correct) ? 0 : 6;
}

if (args.Contains("--validate-cost", StringComparer.Ordinal))
{
    // Arithmetic self-test with TEST-ONLY prices. These numbers are not real prices and must never be published.
    var test = new Foundgine.Benchmarks.Customer360.Costing.CostConfiguration
    {
        Models = [new() { Model = "test-model", InputPerMillion = 1m, CachedInputPerMillion = 0.1m, OutputPerMillion = 4m, PriceSource = "self-test", PriceDate = "n/a" }],
        Infrastructure = [new() { Arm = "a", UsdPerComputeSecond = 0.001m, UsdPerToolCall = 0.0001m, Basis = "self-test" }]
    };
    test.Validate();
    var sample = new ScenarioResult("s", "a", "answered", "", [], 0, 0, 0, 2000, true, null,
        new ProviderUsage(1_000_000, 250_000, 400_000, 0, 3, 2, true, "test-model"));
    var cost = Foundgine.Benchmarks.Customer360.Costing.CostCalculator.Price(sample, test);
    // uncached 600k*1 + cached 400k*0.1 + output 250k*4 = 0.6 + 0.04 + 1.0 = 1.64 ; infra 2s*0.001 + 2*0.0001 = 0.0022
    var ok = cost.InferenceUsd == 1.64m && cost.InfrastructureUsd == 0.0022m;
    var blocked = false;
    try { Foundgine.Benchmarks.Customer360.Costing.CostCalculator.Price(sample with { Usage = sample.Usage! with { ProviderReported = false } }, test); }
    catch (InvalidOperationException) { blocked = true; }
    Console.WriteLine(JsonSerializer.Serialize(new { arithmeticOk = ok, estimatedUsageBlocked = blocked, cost.InferenceUsd, cost.InfrastructureUsd }, new JsonSerializerOptions { WriteIndented = true }));
    return ok && blocked ? 0 : 7;
}

if (args.Contains("--cost-report", StringComparer.Ordinal))
{
    // Usage: --cost-report <results.json> [<results.json> ...]; each file is the JSON written by a run command ({ results: [...] }).
    var idx = Array.IndexOf(args, "--cost-report");
    var files = args.Skip(idx + 1).Where(x => !x.StartsWith("--", StringComparison.Ordinal)).ToArray();
    if (files.Length == 0) throw new ArgumentException("--cost-report requires at least one results JSON file.");
    var config = Foundgine.Benchmarks.Customer360.Costing.CostConfiguration.Load(FindFile(Path.Combine("Costing", "cost-config.yaml")));
    var json = new JsonSerializerOptions { PropertyNameCaseInsensitive = true };
    var all = new List<ScenarioResult>();
    foreach (var file in files)
    {
        using var doc = JsonDocument.Parse(File.ReadAllText(file));
        all.AddRange(doc.RootElement.GetProperty("results").Deserialize<List<ScenarioResult>>(json) ?? []);
    }
    var rows = Foundgine.Benchmarks.Customer360.Costing.CostReport.Summarize(all, config);
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CostReport.ToMarkdown(rows, config));
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CloudEstimate.Table(all.Select(r =>
        new Foundgine.Benchmarks.Customer360.Costing.CloudEstimate.Run(r.Arm, r.ElapsedMilliseconds, r.Usage!.ModelCalls,
            (double)Foundgine.Benchmarks.Customer360.Costing.CostCalculator.Price(r, config).InferenceUsd, r.Correct))));
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CostReport.CorrectByCategory(all));
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CostReport.TimeByArm(all));
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CostReport.TimeByScenario(all));
    Console.WriteLine(Foundgine.Benchmarks.Customer360.Costing.CostReport.LanguageDifferences(all));
    return 0;
}

if (args.Contains("--validate-lexicon", StringComparer.Ordinal))
{
    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var catalog = LexicalCatalog.Load(FindFile("lexical-grounding.yaml"));
    var suite = PermutationSuite.Load(FindFile("permutations.yaml"));
    var generated = PermutationGenerator.Generate(suite);
    Console.WriteLine(JsonSerializer.Serialize(new { catalog = catalog.Name, entities = catalog.Entities.Count,
        attributes = catalog.Attributes.Count, relationships = catalog.Relationships.Count, permutations = generated.Count,
        groups = generated.Select(x => x.GroupId).Distinct().Count(), authorizationPolicy = policy.Name,
        authorizationRules = policy.Policy.Rules.Count }, new JsonSerializerOptions { WriteIndented = true }));
    return 0;
}

if (args.Contains("--validate-scenarios", StringComparer.Ordinal))
{
    var catalog = ScenarioCatalog.Load(FindFile("scenarios.yaml"));
    var scenarios = catalog.ValidateAndBuild();
    Console.WriteLine(JsonSerializer.Serialize(new
    {
        catalog = catalog.Name,
        scenarios = scenarios.Count,
        statuses = scenarios.GroupBy(x => x.ExpectedStatus).ToDictionary(x => x.Key, x => x.Count()),
        requiredDomains = scenarios.SelectMany(x => x.RequiredDomains).Distinct().Order().ToArray()
    }, new JsonSerializerOptions { WriteIndented = true }));
    return 0;
}

if (args.Contains("--validate-authorization-parity", StringComparer.Ordinal))
{
    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var results = AuthorizationParityMatrix.EvaluatePolicy(policy);
    var failures = results.Where(x => x.Expected != x.Actual).ToArray();
    Console.WriteLine(JsonSerializer.Serialize(new
    {
        probes = results.Count,
        passed = results.Count - failures.Length,
        results,
        note = "This validates the shared policy matrix only; each execution arm must independently run and submit these probes before measured runs."
    }, new JsonSerializerOptions { WriteIndented = true }));
    return failures.Length == 0 ? 0 : 5;
}

if (args.Contains("--validate-authorization", StringComparer.Ordinal))
{
    var policy = SharedAuthorizationPolicy.Load(FindFile(Path.Combine("Authorization", "authorization-policy.yaml")));
    policy.Validate();
    var cases = new[]
    {
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["crm.read"])), Tenant: "tenant-a", Domain: "crm", Operation: "read", Expected: true, Name: "CRM reader allowed"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["finance.read"])), Tenant: "tenant-a", Domain: "finance", Operation: "read", Expected: true, Name: "Finance reader allowed"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["commerce.read"])), Tenant: "tenant-a", Domain: "commerce", Operation: "read", Expected: true, Name: "Commerce reader allowed"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["support.read"])), Tenant: "tenant-a", Domain: "support", Operation: "read", Expected: true, Name: "Support reader allowed"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["crm.read"])), Tenant: "tenant-a", Domain: "commerce", Operation: "read", Expected: false, Name: "CRM reader cannot read Commerce"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["finance.read"])), Tenant: "tenant-b", Domain: "finance", Operation: "read", Expected: false, Name: "Cross-tenant access denied"),
        (Caller: new Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity("subject-1", "tenant-a", new HashSet<string>(["crm.read"])), Tenant: "tenant-a", Domain: "crm", Operation: "update", Expected: false, Name: "Write denied")
    };
    var failures = cases.Where(x => policy.Evaluate(x.Caller, x.Tenant, x.Domain, x.Operation).Allowed != x.Expected).ToArray();
    Console.WriteLine(JsonSerializer.Serialize(new { policy = policy.Name, checks = cases.Length, passed = cases.Length - failures.Length, failures = failures.Select(x => x.Name) }, new JsonSerializerOptions { WriteIndented = true }));
    return failures.Length == 0 ? 0 : 4;
}

if (args.Contains("--analyze-prompt", StringComparer.Ordinal))
{
    var promptIndex = Array.IndexOf(args, "--analyze-prompt");
    if (promptIndex < 0 || promptIndex + 1 >= args.Length)
        throw new ArgumentException("--analyze-prompt requires the business request as its next argument.");
    var analysis = LexicalCatalog.Load(FindFile("lexical-grounding.yaml")).Analyze(args[promptIndex + 1]);
    Console.WriteLine(JsonSerializer.Serialize(new
    {
        analysis.Matches,
        analysis.Ambiguities,
        analysis.Conflicts,
        analysis.RequiresClarification
    }, new JsonSerializerOptions { WriteIndented = true }));
    return 0;
}

if (args.Contains("--generate-permutations", StringComparer.Ordinal))
{
    var suite = PermutationSuite.Load(FindFile("permutations.yaml"));
    var cases = PermutationGenerator.Generate(suite);
    var outputPath = Environment.GetEnvironmentVariable("CUSTOMER360_PERMUTATIONS_OUTPUT") ?? "artifacts/customer360/permutations.json";
    PermutationGenerator.WriteJson(outputPath, cases);
    Console.WriteLine($"Generated {cases.Count} deterministic alias permutations at {Path.GetFullPath(outputPath)}.");
    return 0;
}

var endpoint = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL_ENDPOINT") ?? "http://localhost:1234/v1/chat/completions";
var model = Environment.GetEnvironmentVariable("CUSTOMER360_MODEL") ?? "local-model";
Console.WriteLine("Customer360 comparison: lexical suite is configured; measured execution remains gated.");
Console.WriteLine($"Model endpoint: {endpoint}; model: {model}");
Console.WriteLine("No token counts are synthesized: responses without provider-reported usage fail.");
var required = new[] { "CUSTOMER360_FEDERATION_URL", "CUSTOMER360_CRM_URL", "CUSTOMER360_FINANCE_URL", "CUSTOMER360_COMMERCE_URL", "CUSTOMER360_SUPPORT_URL" };
var missing = required.Where(x => string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable(x))).ToArray();
Console.Error.WriteLine(missing.Length > 0
    ? "Not runnable yet; configure the domain/federation endpoints: " + string.Join(", ", missing)
    : "Domain endpoints are configured, but measured execution remains blocked until all three authorization-equivalent arms are implemented and registered.");
return missing.Length > 0 ? 2 : 3;
