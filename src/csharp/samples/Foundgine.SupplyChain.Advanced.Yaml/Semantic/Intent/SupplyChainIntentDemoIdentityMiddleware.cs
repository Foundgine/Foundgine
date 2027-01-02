using System.Security.Claims;
using System.Text.RegularExpressions;
using Microsoft.AspNetCore.Http;

namespace Foundgine.SupplyChain.Advanced.Yaml.Intent;

/// <summary>
/// Development-only bridge for the sample's X-Foundgine-* demonstration headers.
/// Production hosts must populate HttpContext.User through real authentication middleware.
/// </summary>
public sealed class SupplyChainIntentDemoIdentityMiddleware(RequestDelegate next)
{
    private static readonly Regex UserPattern = new(@"^[a-z0-9][a-z0-9._@-]{0,63}\z", RegexOptions.CultureInvariant);

    public async Task InvokeAsync(HttpContext context)
    {
        if (context.User.Identity?.IsAuthenticated != true)
        {
            var claims = new List<Claim>();
            var tenant = context.Request.Headers[IntentCaller.TenantHeader].FirstOrDefault();
            var role = context.Request.Headers[IntentCaller.RoleHeader].FirstOrDefault();
            // Lower-cased so that "Alice" and "alice" cannot pass as two people. A malformed name is ignored,
            // which leaves the caller unnamed and therefore unable to write.
            var user = context.Request.Headers[IntentCaller.UserHeader].FirstOrDefault()?.Trim().ToLowerInvariant();
            if (user is not null && UserPattern.IsMatch(user))
                claims.Add(new Claim("sub", user));
            if (!string.IsNullOrWhiteSpace(tenant))
                claims.Add(new Claim(IntentCaller.TenantClaim, tenant));
            if (!string.IsNullOrWhiteSpace(role))
                claims.Add(new Claim(ClaimTypes.Role, role));
            context.User = new ClaimsPrincipal(new ClaimsIdentity(claims, "FoundgineDemoHeaders"));
        }

        await next(context).ConfigureAwait(false);
    }
}
