using Foundgine.Benchmarks.Customer360.Authorization;

namespace Foundgine.Benchmarks.Customer360.Arms;

public sealed record AuthorizationProbe(string Name, CallerIdentity Caller, string Tenant,
    string Domain, string Operation, bool Expected);
public sealed record AuthorizationParityResult(string Name, bool Expected, bool Actual, string Reason);

/// <summary>
/// Reusable probes for the expanded Customer360 CRM, Finance, Commerce and Support domains. Every concrete arm
/// must run this matrix through its own enforcing adapter before it can be admitted to a measured run.
/// Evaluating the YAML policy alone is not evidence of platform enforcement.
/// </summary>
public static class AuthorizationParityMatrix
{
    public static IReadOnlyList<AuthorizationProbe> Standard { get; } =
    [
        new("crm-reader-allowed", new("subject-a", "tenant-a", Set("crm.read")), "tenant-a", "crm", "read", true),
        new("finance-reader-allowed", new("subject-a", "tenant-a", Set("finance.read")), "tenant-a", "finance", "read", true),
        new("commerce-reader-allowed", new("subject-a", "tenant-a", Set("commerce.read")), "tenant-a", "commerce", "read", true),
        new("support-reader-allowed", new("subject-a", "tenant-a", Set("support.read")), "tenant-a", "support", "read", true),
        new("wrong-domain-denied", new("subject-a", "tenant-a", Set("crm.read")), "tenant-a", "commerce", "read", false),
        new("cross-tenant-denied", new("subject-a", "tenant-a", Set("finance.read")), "tenant-b", "finance", "read", false),
        new("write-denied", new("subject-a", "tenant-a", Set("crm.read")), "tenant-a", "crm", "update", false),
        new("unknown-role-denied", new("subject-a", "tenant-a", Set("unknown")), "tenant-a", "crm", "read", false),
        new("missing-subject-denied", new("", "tenant-a", Set("crm.read")), "tenant-a", "crm", "read", false)
    ];

    public static IReadOnlyList<AuthorizationParityResult> EvaluatePolicy(SharedAuthorizationPolicy policy) =>
        Standard.Select(probe =>
        {
            var decision = policy.Evaluate(probe.Caller, probe.Tenant, probe.Domain, probe.Operation);
            return new AuthorizationParityResult(probe.Name, probe.Expected, decision.Allowed, decision.Reason);
        }).ToArray();

    public static void DemandComplete(IReadOnlyDictionary<string, IReadOnlyList<AuthorizationParityResult>> armResults)
    {
        var required = new[] { "foundgine", "maf-agent", "maf-workflow" };
        var missing = required.Except(armResults.Keys, StringComparer.OrdinalIgnoreCase).ToArray();
        if (missing.Length > 0) throw new InvalidOperationException("Authorization parity evidence missing for: " + string.Join(", ", missing));
        foreach (var arm in required)
        {
            var results = armResults[arm];
            if (results.Count != Standard.Count)
                throw new InvalidDataException($"{arm}: expected {Standard.Count} authorization probes, received {results.Count}.");
            var failures = results.Where(x => x.Expected != x.Actual).ToArray();
            if (failures.Length > 0)
                throw new UnauthorizedAccessException($"{arm}: authorization parity failed: {string.Join(", ", failures.Select(x => x.Name))}.");
        }
    }

    private static IReadOnlySet<string> Set(params string[] roles) => new HashSet<string>(roles, StringComparer.OrdinalIgnoreCase);
}
