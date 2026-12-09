namespace Foundgine.Federation;

/// <summary>How the orchestrator reaches a domain: in-process or over HTTP. The bearer token is the caller's, never minted here.</summary>
public interface IDomainEndpoint
{
    string Domain { get; }
    /// <summary>Live metadata fingerprint published by the domain; compared with the pinned definition before planning.</summary>
    string Fingerprint();
    DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken);
}

public static class DomainEndpoints
{
    /// <summary>In-process endpoint. Resolves the token with the domain's own caller table and re-checks claims in the provider.</summary>
    public static IDomainEndpoint InProcess(MemoryDomain provider, FederationDefinition trust) => new InProcessEndpoint(provider, trust);

    public static IReadOnlyDictionary<string, IDomainEndpoint> ByDomain(IEnumerable<IDomainEndpoint> endpoints)
    {
        var map = new Dictionary<string, IDomainEndpoint>(StringComparer.Ordinal);
        foreach (var e in endpoints)
            if (!map.TryAdd(e.Domain, e)) throw new ArgumentException("duplicate endpoint " + e.Domain);
        return map;
    }

    private sealed class InProcessEndpoint(MemoryDomain provider, FederationDefinition trust) : IDomainEndpoint
    {
        public string Domain => provider.Definition.Name;
        public string Fingerprint() => provider.Definition.Fingerprint;
        public DomainResponse Execute(string capability, IReadOnlyList<string>? identities, string asOf, string? bearerToken)
        {
            var caller = bearerToken is null ? null : trust.CallerByToken(bearerToken);
            IReadOnlySet<string> claims = caller is null ? new HashSet<string>() : new HashSet<string>(caller.Claims, StringComparer.Ordinal);
            return provider.Execute(capability, identities, asOf, claims);
        }
    }
}
