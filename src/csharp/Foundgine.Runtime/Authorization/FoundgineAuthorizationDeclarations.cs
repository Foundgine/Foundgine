namespace Foundgine.Runtime.Authorization;

/// <summary>An actor member bound to a claim of the authenticated principal.</summary>
public sealed record FoundgineDeclaredClaim(string Member, string ClaimName);

/// <summary>A declared claim scope: reads of <paramref name="Entity"/> are narrowed by the claim on <paramref name="Member"/>.</summary>
public sealed record FoundgineDeclaredScope(string Entity, string ClaimName, string Member);

/// <summary>A warrant capability implied by a role declaration, for example <c>Order.read</c> / <c>read</c>.</summary>
public sealed record FoundgineDeclaredCapability(string Capability, string Operation);

/// <summary>Refines declared roles. Obtained through <see cref="FoundgineAuthorizationModel.WithOverlay{TActor}"/>.</summary>
public sealed class FoundgineAuthorizationOverlayBuilder<TActor>
{
    private readonly Dictionary<string, List<AuthorizationRuleDefinition>> _roles;

    internal FoundgineAuthorizationOverlayBuilder(Dictionary<string, List<AuthorizationRuleDefinition>> roles) => _roles = roles;

    /// <summary>The roles this overlay may refine.</summary>
    public IReadOnlyCollection<string> Roles => _roles.Keys.ToArray();

    /// <summary>Selects a declared role.</summary>
    /// <exception cref="InvalidOperationException">The role is not part of the base declaration.</exception>
    public FoundgineRoleAuthorizationBuilder<TActor> Role(string role)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(role);
        return _roles.TryGetValue(role, out var rules)
            ? new FoundgineRoleAuthorizationBuilder<TActor>(rules)
            : throw new InvalidOperationException(
                $"Role '{role}' is not declared. An overlay can only refine: {string.Join(", ", _roles.Keys.Order(StringComparer.Ordinal))}.");
    }
}
