using System.Security.Claims;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

/// <summary>
/// The CoffeeBeanery benchmark deliberately compares execution overhead rather than business authorization.
/// This fixed principal preserves the previous AllowAllSemanticAuthorizationPolicy behavior while making
/// the grant explicit and reviewable through the fluent authorization API. It is not built from HTTP input.
/// </summary>
public static class CoffeeBeaneryBenchmarkAuthorization
{
    public const string Role = "benchmark";

    private static readonly ClaimsPrincipal Principal = new(
        new ClaimsIdentity(
            [new Claim(ClaimTypes.Role, Role)],
            authenticationType: "CoffeeBeanery.Benchmark",
            nameType: ClaimTypes.Name,
            roleType: ClaimTypes.Role));

    public static ClaimsPrincipal CreatePrincipal() => Principal;
}
