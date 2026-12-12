using System.Security.Claims;
using System.Text.Encodings.Web;
using Foundgine.Federation;
using Microsoft.AspNetCore.Authentication;
using Microsoft.Extensions.Options;

namespace Foundgine.Federation.Host;

/// <summary>DEVELOPMENT ONLY. Authenticates the static tokens in <c>dev-callers.yaml</c>.</summary>
public sealed class DevelopmentCallerAuthenticationHandler(
    IOptionsMonitor<AuthenticationSchemeOptions> options, ILoggerFactory logger, UrlEncoder encoder,
    FederationDefinition federation)
    : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
{
    public const string SchemeName = "DevelopmentCaller";

    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        const string prefix = "Bearer ";
        var header = Request.Headers.Authorization.ToString();
        if (!header.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            return Task.FromResult(AuthenticateResult.NoResult());
        var caller = federation.CallerByToken(header[prefix.Length..].Trim());
        if (caller is null) return Task.FromResult(AuthenticateResult.Fail("Unknown development token."));

        var claims = new List<Claim> { new("sub", caller.Name), new("tenant_id", caller.Tenant) };
        claims.AddRange(caller.Claims.Select(claim => new Claim("scope", claim)));
        var principal = new ClaimsPrincipal(new ClaimsIdentity(claims, SchemeName));
        return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, SchemeName)));
    }
}

/// <summary>
/// Reads the caller's domain claims from the principal the authentication middleware has already validated.
/// It answers only for the token on the current request.
/// </summary>
public sealed class PrincipalCallerClaimsResolver(IHttpContextAccessor accessor) : ICallerClaimsResolver
{
    public CallerContext Resolve(string? bearerToken)
    {
        var claims = ResolveClaims(bearerToken);
        return new CallerContext(claims.Count == 0 ? null : accessor.HttpContext?.User.FindFirst("tenant_id")?.Value, claims);
    }

    public IReadOnlySet<string> ResolveClaims(string? bearerToken)
    {
        var http = accessor.HttpContext;
        if (http?.User.Identity?.IsAuthenticated != true || string.IsNullOrEmpty(bearerToken) ||
            !string.Equals(http.Request.Headers.Authorization.ToString(), "Bearer " + bearerToken, StringComparison.OrdinalIgnoreCase))
            return new HashSet<string>(StringComparer.Ordinal);
        return ClaimsOf(http.User);
    }

    public static IReadOnlySet<string> ClaimsOf(ClaimsPrincipal user) => user
        .FindAll(claim => claim.Type is "scope" or "scp" or "roles")
        .SelectMany(claim => claim.Value.Split(' ', StringSplitOptions.RemoveEmptyEntries))
        .ToHashSet(StringComparer.Ordinal);
}
