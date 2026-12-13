package com.foundgine.federation;

import java.util.Set;

/** Resolves a bearer credential at the domain boundary. Production hosts should delegate to their identity provider. */
@FunctionalInterface
public interface CallerClaimsResolver {
    Set<String> resolveClaims(String bearerToken);

    /**
     * Resolves the caller's tenant together with its claims. The default has no tenant, so a resolver that does not
     * override it cannot read any tenant's data: the domain fails closed.
     */
    default CallerContext resolve(String bearerToken) { return new CallerContext(null, resolveClaims(bearerToken)); }

    /** The identity a domain acts for: the tenant whose data it may read, and the claims it holds. */
    record CallerContext(String tenant, Set<String> claims) {}
}
