package com.foundgine.federation;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** How the orchestrator reaches a domain. The bearer token is forwarded unchanged and never minted here. */
public interface DomainEndpoint {
    String domain();
    DomainMetadata metadata();
    MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken);

    /** One page of a record listing. An endpoint that does not page returns everything; the orchestrator trims it. */
    default MemoryDomain.Response executePage(String capability, String asOf, String bearerToken, String after, int limit) {
        return execute(capability, null, asOf, bearerToken);
    }

    /** A filtered page. An endpoint that cannot filter refuses, and never returns unfiltered rows. */
    default MemoryDomain.Response executeFiltered(String capability, String asOf, String bearerToken, String after, int limit,
                                                  List<RecordFilters.FieldFilter> filters) {
        throw new UnsupportedOperationException(domain() + " cannot filter records");
    }

    /** YAML-backed resolver for the local demo only. Production hosts must supply an IdP-backed resolver. */
    static CallerClaimsResolver developmentCallerResolver(Definitions.Federation trust) {
        return new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String bearerToken) { return resolve(bearerToken).claims(); }
            @Override public CallerContext resolve(String bearerToken) {
                var caller = bearerToken == null ? null : trust.callerByToken(bearerToken);
                return caller == null ? new CallerContext(null, Set.of()) : new CallerContext(caller.tenant(), Set.copyOf(caller.claims()));
            }
        };
    }

    /** In-process demo adapter. Uses the YAML development caller table; production adapters must supply an IdP-backed resolver. */
    static DomainEndpoint inProcess(MemoryDomain provider, Definitions.Federation trust) {
        return inProcess(provider, developmentCallerResolver(trust));
    }

    /** In-process host adapter with an independently supplied domain-boundary authenticator. */
    static DomainEndpoint inProcess(MemoryDomain provider, CallerClaimsResolver callerResolver) {
        return new DomainEndpoint() {
            public String domain() { return provider.definition().name(); }
            public DomainMetadata metadata() { return provider.metadata(); }
            public MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken) {
                return provider.execute(capability, identities, asOf, callerResolver.resolve(bearerToken));
            }
            public MemoryDomain.Response executePage(String capability, String asOf, String bearerToken, String after, int limit) {
                return provider.execute(capability, null, asOf, callerResolver.resolve(bearerToken), after, limit);
            }
            public MemoryDomain.Response executeFiltered(String capability, String asOf, String bearerToken, String after, int limit,
                                                         List<RecordFilters.FieldFilter> filters) {
                return provider.execute(capability, null, asOf, callerResolver.resolve(bearerToken), after, limit, filters);
            }
        };
    }

    static Map<String, DomainEndpoint> byDomain(List<DomainEndpoint> endpoints) {
        var map = new java.util.LinkedHashMap<String, DomainEndpoint>();
        for (var e : endpoints) if (map.put(e.domain(), e) != null) throw new IllegalArgumentException("duplicate endpoint " + e.domain());
        return map;
    }
}
