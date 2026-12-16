using YamlDotNet.Serialization;
using YamlDotNet.Serialization.NamingConventions;

namespace Foundgine.Benchmarks.Customer360.Authorization;

public sealed class SharedAuthorizationPolicy
{
    public int Version { get; init; }
    public string Name { get; init; } = "";
    public IdentitySources Identity { get; init; } = new();
    public PolicyDefinition Policy { get; init; } = new();

    public static SharedAuthorizationPolicy Load(string path) => new DeserializerBuilder()
        .WithNamingConvention(CamelCaseNamingConvention.Instance).IgnoreUnmatchedProperties().Build()
        .Deserialize<SharedAuthorizationPolicy>(File.ReadAllText(path));

    public void Validate()
    {
        if (Version != 1) throw new InvalidDataException($"Unsupported authorization policy version: {Version}.");
        if (!Policy.DefaultEffect.Equals("deny", StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("Customer360 benchmark policy must use default_effect: deny.");
        if (Identity.TenantSource != "host" || Identity.SubjectSource != "host" || Identity.RolesSource != "host")
            throw new InvalidDataException("Caller subject, tenant and roles must all originate from the host.");
        if (Policy.Rules.Count == 0 || Policy.Rules.Any(x => string.IsNullOrWhiteSpace(x.Id) || x.Domains.Count == 0 || x.Operations.Count == 0))
            throw new InvalidDataException("Authorization rules require an id, at least one domain and at least one operation.");
    }

    public AuthorizationDecision Evaluate(CallerIdentity caller, string tenantId, string domain, string operation)
    {
        Validate();
        if (string.IsNullOrWhiteSpace(caller.SubjectId) || string.IsNullOrWhiteSpace(caller.TenantId))
            return AuthorizationDecision.Deny("missing_host_identity");
        if (!StringComparer.Ordinal.Equals(caller.TenantId, tenantId))
            return AuthorizationDecision.Deny("tenant_mismatch");
        var matching = Policy.Rules.Where(rule =>
            rule.Domains.Contains(domain, StringComparer.OrdinalIgnoreCase) &&
            rule.Operations.Contains(operation, StringComparer.OrdinalIgnoreCase) &&
            rule.Roles.Any(required => caller.Roles.Any(actual =>
                actual.Equals(required, StringComparison.OrdinalIgnoreCase)))).ToArray();
        if (matching.Any(x => x.Effect.Equals("deny", StringComparison.OrdinalIgnoreCase)))
            return AuthorizationDecision.Deny("explicit_deny");
        if (matching.Any(x => x.Effect.Equals("allow", StringComparison.OrdinalIgnoreCase)))
            return AuthorizationDecision.Allow(matching.Where(x => x.Effect.Equals("allow", StringComparison.OrdinalIgnoreCase)).Select(x => x.Id).ToArray());
        return AuthorizationDecision.Deny("default_deny");
    }
}

public sealed class IdentitySources
{
    public string TenantSource { get; init; } = "host";
    public string SubjectSource { get; init; } = "host";
    public string RolesSource { get; init; } = "host";
}
public sealed class PolicyDefinition
{
    public string DefaultEffect { get; init; } = "deny";
    public List<AuthorizationRule> Rules { get; init; } = [];
}
public sealed class AuthorizationRule
{
    public string Id { get; init; } = "";
    public string Effect { get; init; } = "deny";
    public List<string> Roles { get; init; } = [];
    public List<string> Domains { get; init; } = [];
    public List<string> Operations { get; init; } = [];
}
public sealed record CallerIdentity(string SubjectId, string TenantId, IReadOnlySet<string> Roles);
public sealed record AuthorizationDecision(bool Allowed, string Reason, IReadOnlyList<string> MatchedRules)
{
    public static AuthorizationDecision Deny(string reason) => new(false, reason, []);
    public static AuthorizationDecision Allow(IReadOnlyList<string> rules) => new(true, "allowed", rules);
}
