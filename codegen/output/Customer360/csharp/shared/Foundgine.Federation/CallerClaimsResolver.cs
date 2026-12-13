namespace Foundgine.Federation;

/// <summary>Resolves a bearer credential at the domain boundary. Production hosts should delegate to their identity provider.</summary>
public interface ICallerClaimsResolver
{
    IReadOnlySet<string> ResolveClaims(string? bearerToken);

    /// <summary>
    /// Resolves the caller's tenant together with its claims. The default has no tenant, so a resolver that does not
    /// override it cannot read any tenant's data: the domain fails closed.
    /// </summary>
    CallerContext Resolve(string? bearerToken) => new(null, ResolveClaims(bearerToken));
}

/// <summary>The identity a domain acts for: the tenant whose data it may read, and the claims it holds.</summary>
public sealed record CallerContext(string? Tenant, IReadOnlySet<string> Claims);
