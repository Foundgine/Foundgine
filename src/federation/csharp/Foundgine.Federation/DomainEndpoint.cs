namespace Foundgine.Federation;

/// <summary>Versioned metadata published by a domain host and pinned by the federation definition.</summary>
public sealed record DomainMetadata(string Domain, string Version, string Fingerprint,
    IReadOnlyList<string> Models, IReadOnlyDictionary<string, IReadOnlyList<string>> Capabilities);

/// <summary>How the orchestrator reaches a domain. The bearer token is forwarded unchanged and never minted here.</summary>
public interface IDomainEndpoint
{
    string Domain { get; }
    DomainMetadata Metadata();
    DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken);

    /// <summary>One page of a record listing. An endpoint that does not page returns everything; the orchestrator trims it.</summary>
    DomainResponse ExecutePage(string capability, string asOf, string? bearerToken, string? after, int limit) =>
        Execute(capability, null, asOf, bearerToken);

    /// <summary>A filtered page. An endpoint that cannot filter refuses, and never returns unfiltered rows.</summary>
    DomainResponse ExecuteFiltered(string capability, string asOf, string? bearerToken, string? after, int limit,
        IReadOnlyList<FieldFilter> filters) => throw new NotSupportedException($"{Domain} cannot filter records");
}

public static class DomainEndpoints
{
    /// <summary>In-process demo adapter. Uses the YAML development caller table; production adapters must supply an IdP-backed resolver.</summary>
    public static ICallerClaimsResolver ForDevelopmentCallers(FederationDefinition trust) => new DevelopmentCallerClaimsResolver(trust);

    public static IDomainEndpoint InProcess(MemoryDomain provider, FederationDefinition trust) =>
        InProcess(provider, ForDevelopmentCallers(trust));

    /// <summary>In-process host adapter with an independently supplied domain-boundary authenticator.</summary>
    public static IDomainEndpoint InProcess(MemoryDomain provider, ICallerClaimsResolver callerResolver) =>
        new InProcessEndpoint(provider, callerResolver);

    public static IReadOnlyDictionary<string, IDomainEndpoint> ByDomain(IEnumerable<IDomainEndpoint> endpoints)
    {
        var map = new Dictionary<string, IDomainEndpoint>(StringComparer.Ordinal);
        foreach (var e in endpoints)
            if (!map.TryAdd(e.Domain, e)) throw new ArgumentException("duplicate endpoint " + e.Domain);
        return map;
    }

    private sealed class InProcessEndpoint(MemoryDomain provider, ICallerClaimsResolver callerResolver) : IDomainEndpoint
    {
        public string Domain => provider.Definition.Name;
        public DomainMetadata Metadata() => provider.Metadata();
        public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken) =>
            provider.Execute(capability, identities, asOf, callerResolver.Resolve(bearerToken));
        public DomainResponse ExecutePage(string capability, string asOf, string? bearerToken, string? after, int limit) =>
            provider.Execute(capability, null, asOf, callerResolver.Resolve(bearerToken), after, limit);
        public DomainResponse ExecuteFiltered(string capability, string asOf, string? bearerToken, string? after, int limit,
            IReadOnlyList<FieldFilter> filters) =>
            provider.Execute(capability, null, asOf, callerResolver.Resolve(bearerToken), after, limit, filters);
    }

    private sealed class DevelopmentCallerClaimsResolver(FederationDefinition trust) : ICallerClaimsResolver
    {
        public CallerContext Resolve(string? bearerToken)
        {
            var caller = bearerToken is null ? null : trust.CallerByToken(bearerToken);
            return caller is null ? new CallerContext(null, new HashSet<string>(StringComparer.Ordinal))
                : new CallerContext(caller.Tenant, new HashSet<string>(caller.Claims, StringComparer.Ordinal));
        }

        public IReadOnlySet<string> ResolveClaims(string? bearerToken)
        {
            var caller = bearerToken is null ? null : trust.CallerByToken(bearerToken);
            return caller is null ? new HashSet<string>(StringComparer.Ordinal) : new HashSet<string>(caller.Claims, StringComparer.Ordinal);
        }
    }
}
