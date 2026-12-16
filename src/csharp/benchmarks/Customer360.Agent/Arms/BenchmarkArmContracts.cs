using Foundgine.Benchmarks.Customer360.Authorization;
using Foundgine.Benchmarks.Customer360.Contracts;

namespace Foundgine.Benchmarks.Customer360.Arms;

/// <summary>Every arm receives the same host identity, tenant, policy and scenario.</summary>
public sealed record ArmExecutionContext(Foundgine.Benchmarks.Customer360.Authorization.CallerIdentity Caller, string TenantId,
    SharedAuthorizationPolicy AuthorizationPolicy, CancellationToken CancellationToken,
    string CallerBearerToken, string AsOf);

public interface ICustomer360BenchmarkArm
{
    string Id { get; }
    Task<ScenarioResult> ExecuteAsync(Scenario scenario, ArmExecutionContext context);
}

/// <summary>Common preflight used by every tool adapter before domain access.</summary>
public static class AuthorizationParityGate
{
    public static AuthorizationDecision Demand(ArmExecutionContext context, string domain, string operation)
    {
        var decision = context.AuthorizationPolicy.Evaluate(context.Caller, context.TenantId, domain, operation);
        if (!decision.Allowed)
            throw new UnauthorizedAccessException($"Customer360 access denied ({decision.Reason}) for {domain}:{operation}.");
        return decision;
    }
}

public sealed class BenchmarkArmRegistry(IEnumerable<ICustomer360BenchmarkArm> arms)
{
    private static readonly string[] Required = ["foundgine", "maf-agent", "maf-workflow"];
    private readonly IReadOnlyDictionary<string, ICustomer360BenchmarkArm> _arms = arms
        .ToDictionary(x => x.Id, StringComparer.OrdinalIgnoreCase);

    public IReadOnlyList<ICustomer360BenchmarkArm> RequireAll()
    {
        var missing = Required.Except(_arms.Keys, StringComparer.OrdinalIgnoreCase).ToArray();
        if (missing.Length != 0)
            throw new InvalidOperationException("Benchmark execution blocked; missing executable arms: " + string.Join(", ", missing));
        return Required.Select(x => _arms[x]).ToArray();
    }
}
