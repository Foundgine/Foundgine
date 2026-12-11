package com.foundgine.federation;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** How the orchestrator reaches a domain: in-process or over HTTP. The bearer token is the caller's, never minted here. */
public interface DomainEndpoint {
    String domain();
    /** Live metadata fingerprint published by the domain; compared with the pinned definition before planning. */
    String fingerprint();
    MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken);

    /** In-process endpoint. Resolves the token with the domain's own caller table and re-checks claims in the provider. */
    static DomainEndpoint inProcess(MemoryDomain provider, Definitions.Federation trust) {
        return new DomainEndpoint() {
            public String domain() { return provider.definition().name(); }
            public String fingerprint() { return provider.definition().fingerprint(); }
            public MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken) {
                var caller = bearerToken == null ? null : trust.callerByToken(bearerToken);
                Set<String> claims = caller == null ? Set.of() : Set.copyOf(caller.claims());
                return provider.execute(capability, identities, asOf, claims);
            }
        };
    }

    static Map<String, DomainEndpoint> byDomain(List<DomainEndpoint> endpoints) {
        var map = new java.util.LinkedHashMap<String, DomainEndpoint>();
        for (var e : endpoints) if (map.put(e.domain(), e) != null) throw new IllegalArgumentException("duplicate endpoint " + e.domain());
        return map;
    }
}
