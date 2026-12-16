using System.Diagnostics;
using System.Text.Json;
using Foundgine.Benchmarks.Customer360.Contracts;
using Foundgine.Federation;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>
/// Conventional hand-coded web API baseline. Each scenario's <c>baselinePlan</c> is the fixed capability fan-out a developer would
/// hard-code for that endpoint: call crm.ListCustomers, call each listed capability, intersect on the shared customer identity.
/// It calls the same independently secured domain endpoints with the forwarded bearer token and never calls a model, so inference
/// cost is a measured zero. Free-form requests with no plan (ambiguous, unknown subject) are what a typed API cannot interpret:
/// it reports "unsupported", and the shared scorer decides whether that matches the expectation.
/// </summary>
public sealed class DeterministicWebApiArm : ICustomer360BenchmarkArm, IDisposable
{
    private readonly IReadOnlyDictionary<string, HttpDomainEndpoint> endpoints;
    public string Id => "web-api-deterministic";

    public DeterministicWebApiArm(string definitionsRoot)
    {
        var federation = FederationDefinitions.Load(definitionsRoot);
        endpoints = federation.Domains.ToDictionary(d => d.Name, d => new HttpDomainEndpoint(d.Name, new Uri(d.Endpoint, UriKind.Absolute)), StringComparer.OrdinalIgnoreCase);
    }

    public Task<ScenarioResult> ExecuteAsync(Scenario scenario, ArmExecutionContext context)
    {
        var started = Stopwatch.GetTimestamp();
        var calls = 0;
        try
        {
            foreach (var domain in scenario.RequiredDomains) AuthorizationParityGate.Demand(context, domain, "read");
            if (string.IsNullOrWhiteSpace(context.CallerBearerToken)) throw new UnauthorizedAccessException("A host-issued caller bearer token is required.");

            var plan = scenario.BaselinePlan ?? [];
            if (plan.Count == 0)
                return Done(scenario, "unsupported", "This typed API has no endpoint for the request.", [], started, calls);

            HashSet<string> Call(string domain, string capability)
            {
                calls++;
                return endpoints[domain].Execute(capability, null, context.AsOf, context.CallerBearerToken).Rows.Select(r => r.Identity).ToHashSet(StringComparer.Ordinal);
            }

            var matched = Call("crm", "ListCustomers");
            foreach (var step in plan)
            {
                var parts = step.Split('.', 2);
                matched.IntersectWith(Call(parts[0], parts[1]));
            }
            var evidence = matched.Order(StringComparer.Ordinal).Select(id => JsonSerializer.Serialize(new { CustomerNumber = id })).ToArray();
            return Done(scenario, "answered", $"{matched.Count} customers matched.", evidence, started, calls);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            var status = e is UnauthorizedAccessException or DomainAccessDeniedException ? "denied" : "error";
            return Task.FromResult(new ScenarioResult(scenario.Id, Id, status, "", [], 0, 0, 0, Elapsed(started), false, e.Message, Usage(calls)));
        }
    }

    private Task<ScenarioResult> Done(Scenario s, string status, string answer, IReadOnlyList<string> evidence, long started, int calls) =>
        Task.FromResult(new ScenarioResult(s.Id, Id, status, answer, evidence, 0, 0, 0, Elapsed(started),
            ScenarioScorer.IsCorrect(s, status, answer, evidence), null, Usage(calls)));

    private static double Elapsed(long started) => Stopwatch.GetElapsedTime(started).TotalMilliseconds;
    private static ProviderUsage Usage(int calls) => new(0, 0, 0, 0, ModelCalls: 0, ToolCalls: calls, ProviderReported: true);

    public void Dispose() { foreach (var e in endpoints.Values) e.Dispose(); }
}
