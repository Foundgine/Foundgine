using Foundgine.Federation;

// usage: Harness <repository root> security|integrity
if (args.Length != 2 || args[1] is not ("security" or "integrity"))
{
    Console.Error.WriteLine("usage: Harness <repository root> security|integrity");
    return 2;
}
return args[1] == "security" ? SecurityHarness.Run(args[0]) : IntegrityHarness.Run(args[0]);

internal static class Checks
{
    public static int Run(IEnumerable<(string Id, Func<string?> Check)> checks, Func<int, int, string> footer)
    {
        int total = 0, failed = 0;
        foreach (var (id, check) in checks)
        {
            string? problem;
            try { problem = check(); }
            catch (Exception e) { problem = e.GetType().Name + ": " + e.Message; }
            total++;
            if (problem is not null) failed++;
            Console.WriteLine(id + (problem is null ? " OUTCOME_OK" : " FAIL " + problem));
        }
        Console.WriteLine(footer(total, failed));
        return failed == 0 ? 0 : 1;
    }
}

/// <summary>An in-process domain endpoint that reports each dispatch and can alter the response.</summary>
internal sealed class ProbeEndpoint(IDomainEndpoint inner, Func<Func<DomainResponse>, DomainResponse> through) : IDomainEndpoint
{
    public string Domain => inner.Domain;
    public DomainMetadata Metadata() => inner.Metadata();
    public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken) =>
        through(() => inner.Execute(capability, identities, asOf, bearerToken));
    public DomainResponse ExecutePage(string capability, string asOf, string? bearerToken, string? after, int limit) =>
        through(() => inner.ExecutePage(capability, asOf, bearerToken, after, limit));
    public DomainResponse ExecuteFiltered(string capability, string asOf, string? bearerToken, string? after, int limit,
        IReadOnlyList<FieldFilter> filters) =>
        through(() => inner.ExecuteFiltered(capability, asOf, bearerToken, after, limit, filters));
}

/// <summary>The development caller table, with the tenant or claims replaced. Null keeps the real value.</summary>
internal sealed class OverrideResolver(ICallerClaimsResolver real, string? tenant, IReadOnlySet<string>? claims) : ICallerClaimsResolver
{
    public IReadOnlySet<string> ResolveClaims(string? bearerToken) => Resolve(bearerToken).Claims;

    public CallerContext Resolve(string? bearerToken)
    {
        var c = real.Resolve(bearerToken);
        return new CallerContext(tenant ?? c.Tenant, claims ?? c.Claims);
    }
}
