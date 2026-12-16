using System.Diagnostics;
using System.Text.Json;
using Foundgine.Benchmarks.Customer360.Authorization;
using Foundgine.Benchmarks.Customer360.Contracts;
using Foundgine.Federation;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>Executes the canonical Customer360 federation through its generated C# orchestrator.</summary>
public sealed class FoundgineFederationArm : ICustomer360BenchmarkArm, IDisposable
{
    private readonly FederationDefinition federation;
    private readonly IReadOnlyList<HttpDomainEndpoint> endpoints;
    private readonly string entryName;

    public string Id => "foundgine";

    // This arm invokes no model, so zero model usage is a real measurement, not a missing one.
    private static readonly ProviderUsage NoModelUsage = new(0, 0, 0, 0, ModelCalls: 0, ToolCalls: 1, ProviderReported: true);

    public FoundgineFederationArm(string definitionsRoot, string entryName = "customer-360")
    {
        this.entryName = string.IsNullOrWhiteSpace(entryName)
            ? throw new ArgumentException("A federation entry name is required.", nameof(entryName))
            : entryName;
        federation = FederationDefinitions.Load(definitionsRoot);
        endpoints = federation.Domains.Select(domain => new HttpDomainEndpoint(domain.Name, new Uri(domain.Endpoint, UriKind.Absolute))).ToArray();
    }

    public Task<ScenarioResult> ExecuteAsync(Scenario scenario, ArmExecutionContext context)
    {
        ArgumentNullException.ThrowIfNull(scenario);
        ArgumentNullException.ThrowIfNull(context);
        context.CancellationToken.ThrowIfCancellationRequested();

        var started = Stopwatch.GetTimestamp();
        try
        {
            // This benchmark preflight is deliberately separate from Foundgine's own claim checks in Orchestrator.
            foreach (var domain in scenario.RequiredDomains)
                AuthorizationParityGate.Demand(context, domain, "read");

            if (string.IsNullOrWhiteSpace(context.CallerBearerToken))
                throw new UnauthorizedAccessException("A host-issued caller bearer token is required by the Foundgine domain boundary.");

            // The orchestration pre-check consumes identity already authenticated by the benchmark host.
            // The original bearer token is still forwarded unchanged to every independently secured domain.
            var orchestrator = new Orchestrator(federation, endpoints, new HostContextClaimsResolver(context.Caller.Roles));
            var outcome = orchestrator.Ask(entryName, scenario.Prompt, context.CallerBearerToken, context.AsOf);
            var status = outcome.Status switch
            {
                "COMPLETED" => "answered",
                "NEEDS_CLARIFICATION" => "needs_clarification",
                "NOT_FOUND" => "not_found",
                "PARTIAL" => "partial",
                "UNSUPPORTED" => "unsupported",
                "DENIED" => "denied",
                _ => "unsupported"
            };
            var evidence = outcome.Rows.Select(row => JsonSerializer.Serialize(row.Fields.ToDictionary(x => x.Key, x => x.Value)))
                .Concat(outcome.Diagnostics.Select(x => "diagnostic: " + x)).ToArray();
            var answer = outcome.Message;
            var payload = string.Join(Environment.NewLine, evidence);
            var correct = ScenarioScorer.IsCorrect(scenario, status, answer, evidence);
            var elapsed = Stopwatch.GetElapsedTime(started).TotalMilliseconds;
            return Task.FromResult(new ScenarioResult(scenario.Id, Id, status, answer, evidence,
                0, 0, 0, elapsed, correct, null, NoModelUsage));
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            var elapsed = Stopwatch.GetElapsedTime(started).TotalMilliseconds;
            return Task.FromResult(new ScenarioResult(scenario.Id, Id,
                exception is UnauthorizedAccessException ? "denied" : "error", "", [],
                0, 0, 0, elapsed, false, exception.Message, NoModelUsage));
        }
    }

    private sealed class HostContextClaimsResolver(IReadOnlySet<string> hostClaims) : ICallerClaimsResolver
    {
        public IReadOnlySet<string> ResolveClaims(string? bearerToken) =>
            string.IsNullOrWhiteSpace(bearerToken)
                ? new HashSet<string>(StringComparer.OrdinalIgnoreCase)
                : new HashSet<string>(hostClaims, StringComparer.OrdinalIgnoreCase);
    }

    public void Dispose()
    {
        foreach (var endpoint in endpoints) endpoint.Dispose();
    }
}
