package com.foundgine.runtime.authorization;

import java.util.Map;
import java.util.Set;

/**
 * Minimal trusted identity view supplied by an authentication adapter after credential validation.
 * {@code claims} holds single-valued claims; {@code multiValuedClaims} holds claims that can carry several values,
 * such as an authentication-methods claim, and is only consulted for capability evidence.
 */
public record AuthorizationIdentity(boolean authenticated, Set<String> roles, Map<String, String> claims,
        Map<String, Set<String>> multiValuedClaims) {
    public AuthorizationIdentity {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        claims = claims == null ? Map.of() : Map.copyOf(claims);
        multiValuedClaims = multiValuedClaims == null ? Map.of() : Map.copyOf(multiValuedClaims);
    }

    public AuthorizationIdentity(boolean authenticated, Set<String> roles, Map<String, String> claims) {
        this(authenticated, roles, claims, Map.of());
    }
}
