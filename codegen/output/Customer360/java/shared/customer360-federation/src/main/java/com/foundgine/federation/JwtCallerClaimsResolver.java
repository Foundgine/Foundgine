package com.foundgine.federation;

import com.foundgine.workflow.Json;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Domain-boundary claims resolver for real identity providers. It verifies an RS256 JWT (signature, issuer, audience,
 * expiry, not-before) against the IdP's JWKS and returns the claims in {@code scope}, {@code scp} and {@code roles}.
 * Any failure yields an empty claim set, so the domain refuses the call. JDK only.
 */
public final class JwtCallerClaimsResolver implements CallerClaimsResolver {
    /** Validation settings. Supply either {@code jwksJson} (static) or {@code jwksUri}. */
    public record Options(String issuer, String audience, String jwksUri, String jwksJson, Duration clockSkew, Duration minimumRefreshInterval,
                          String tenantClaim) {
        public Options(String issuer, String audience, String jwksUri, String jwksJson) {
            this(issuer, audience, jwksUri, jwksJson, Duration.ofMinutes(1), Duration.ofSeconds(30), "tenant_id");
        }
    }

    private final Options options;
    private final HttpClient http;
    private final Supplier<Instant> clock;
    private final Object gate = new Object();
    private Map<String, PublicKey> keys = Map.of();
    private Instant lastFetch = Instant.MIN;

    public JwtCallerClaimsResolver(Options options) { this(options, null, Instant::now); }

    public JwtCallerClaimsResolver(Options options, HttpClient http, Supplier<Instant> clock) {
        if (blank(options.issuer())) throw new IllegalArgumentException("issuer is required");
        if (blank(options.audience())) throw new IllegalArgumentException("audience is required");
        if (blank(options.jwksJson()) && blank(options.jwksUri())) throw new IllegalArgumentException("jwksJson or jwksUri is required");
        this.options = options;
        this.clock = clock;
        this.http = http != null ? http : blank(options.jwksJson()) ? HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build() : null;
        if (!blank(options.jwksJson())) keys = parseJwks(options.jwksJson());
    }

    @Override
    public Set<String> resolveClaims(String bearerToken) { return resolve(bearerToken).claims(); }

    @Override
    public CallerContext resolve(String bearerToken) {
        var none = new CallerContext(null, Set.of());
        try {
            var caller = validate(bearerToken);
            return caller == null ? none : caller;
        } catch (RuntimeException | java.security.GeneralSecurityException | java.io.IOException e) {
            return none;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return none;
        }
    }

    @SuppressWarnings("unchecked")
    private CallerContext validate(String token) throws java.security.GeneralSecurityException, java.io.IOException, InterruptedException {
        if (blank(token)) return null;
        var parts = token.split("\\.", -1);
        if (parts.length != 3) return null;
        var decoder = Base64.getUrlDecoder();

        var header = (Map<String, Object>) Json.parse(new String(decoder.decode(parts[0]), StandardCharsets.UTF_8));
        // Only RS256 is accepted: never "none", never an HMAC keyed with the public key.
        if (!"RS256".equals(header.get("alg"))) return null;
        var key = findKey((String) header.get("kid"));
        if (key == null) return null;
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        if (!verifier.verify(decoder.decode(parts[2]))) return null;

        var payload = (Map<String, Object>) Json.parse(new String(decoder.decode(parts[1]), StandardCharsets.UTF_8));
        if (!options.issuer().equals(payload.get("iss")) || !hasAudience(payload.get("aud"))) return null;
        var now = clock.get();
        if (!(payload.get("exp") instanceof BigDecimal exp) || !Instant.ofEpochSecond(exp.longValueExact()).plus(options.clockSkew()).isAfter(now)) return null;
        if (payload.get("nbf") instanceof BigDecimal nbf && Instant.ofEpochSecond(nbf.longValueExact()).minus(options.clockSkew()).isAfter(now)) return null;

        var claims = new HashSet<String>();
        for (var name : List.of("scope", "scp", "roles")) {
            var value = payload.get(name);
            if (value instanceof String s) addSplit(claims, s);
            else if (value instanceof List<?> list) for (var item : list) if (item instanceof String s) addSplit(claims, s);
        }
        var tenant = payload.get(options.tenantClaim()) instanceof String s && !s.isEmpty() ? s : null;
        return new CallerContext(tenant, Set.copyOf(claims));
    }

    private boolean hasAudience(Object aud) {
        if (aud instanceof String s) return s.equals(options.audience());
        if (aud instanceof List<?> list) return list.stream().anyMatch(a -> a instanceof String s && s.equals(options.audience()));
        return false;
    }

    private PublicKey findKey(String kid) throws java.io.IOException, InterruptedException {
        synchronized (gate) {
            var known = lookup(kid);
            if (known != null) return known;
            // Unknown key id: the IdP may have rotated. Refetch, but never more often than the minimum interval.
            if (http == null || blank(options.jwksUri())) return null;
            var now = clock.get();
            if (lastFetch != Instant.MIN && Duration.between(lastFetch, now).compareTo(options.minimumRefreshInterval()) < 0) return null;
            lastFetch = now;
            var response = http.send(HttpRequest.newBuilder(URI.create(options.jwksUri())).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) throw new java.io.IOException("JWKS fetch failed: " + response.statusCode());
            keys = parseJwks(response.body());
            return lookup(kid);
        }
    }

    // A token without a kid is accepted only when the JWKS holds exactly one signing key.
    private PublicKey lookup(String kid) {
        if (kid != null) return keys.get(kid);
        return keys.size() == 1 ? keys.values().iterator().next() : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, PublicKey> parseJwks(String json) {
        var result = new HashMap<String, PublicKey>();
        var doc = (Map<String, Object>) Json.parse(json);
        if (!(doc.get("keys") instanceof List<?> list)) return result;
        var index = 0;
        for (var item : list) {
            index++;
            if (!(item instanceof Map<?, ?> raw)) continue;
            var jwk = (Map<String, Object>) raw;
            if (!"RSA".equals(jwk.get("kty"))) continue;
            if (jwk.get("use") instanceof String use && !use.equals("sig")) continue;
            if (!(jwk.get("n") instanceof String n) || !(jwk.get("e") instanceof String e)) continue;
            var kid = jwk.get("kid") instanceof String k ? k : "#" + index;
            try {
                var decoder = Base64.getUrlDecoder();
                var spec = new RSAPublicKeySpec(new BigInteger(1, decoder.decode(n)), new BigInteger(1, decoder.decode(e)));
                result.put(kid, KeyFactory.getInstance("RSA").generatePublic(spec));
            } catch (java.security.GeneralSecurityException | IllegalArgumentException ignored) { /* skip an unusable key */ }
        }
        return result;
    }

    private static void addSplit(Set<String> claims, String value) {
        for (var part : value.split(" ")) if (!part.isBlank()) claims.add(part);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
}
