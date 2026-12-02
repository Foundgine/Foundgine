using System.Security.Claims;

namespace HotChocolate.Shop;

/// <summary>The access rules, written once for the three protocols of this baseline (GraphQL, REST, MCP).</summary>
public static class Access
{
    /// <summary>Row-level rule: null = unrestricted (manager); otherwise the customer_id every row must belong to (-1 = none).</summary>
    public static int? CustomerScope(ClaimsPrincipal user) =>
        user.IsInRole("customer") ? (int.TryParse(user.FindFirst("customer_id")?.Value, out var id) ? id : -1) : null;

    public static bool IsManager(ClaimsPrincipal user) => user.IsInRole("manager");
    public static bool CanReadShop(ClaimsPrincipal user) => IsManager(user) || user.IsInRole("customer");
}
