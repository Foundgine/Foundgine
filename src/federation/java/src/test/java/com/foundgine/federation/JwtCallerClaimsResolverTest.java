package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class JwtCallerClaimsResolverTest {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final KeyPair KEY = generate();
    private static final KeyPair OTHER = generate();
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

    private static KeyPair generate() {
        try { var g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048); return g.generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String jwks(KeyPair pair, String kid) {
        var pub = (RSAPublicKey) pair.getPublic();
        return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"kid\":\"" + kid + "\",\"n\":\"" + B64.encodeToString(unsigned(pub.getModulus().toByteArray()))
                + "\",\"e\":\"" + B64.encodeToString(unsigned(pub.getPublicExponent().toByteArray())) + "\"}]}";
    }

    private static byte[] unsigned(byte[] b) { return b.length > 1 && b[0] == 0 ? java.util.Arrays.copyOfRange(b, 1, b.length) : b; }

    private static String token(KeyPair pair, String payload, String kid, String alg) throws Exception {
        var h = B64.encodeToString(("{\"alg\":\"" + alg + "\",\"typ\":\"JWT\",\"kid\":\"" + kid + "\"}").getBytes(StandardCharsets.UTF_8));
        var p = B64.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        if (alg.equals("none")) return h + "." + p + ".";
        var s = Signature.getInstance("SHA256withRSA"); s.initSign(pair.getPrivate()); s.update((h + "." + p).getBytes(StandardCharsets.US_ASCII));
        return h + "." + p + "." + B64.encodeToString(s.sign());
    }

    private static String token(KeyPair pair, String payload) throws Exception { return token(pair, payload, "k1", "RS256"); }

    private static String claims(String iss, String aud, long expOffset, String extra) {
        return "{\"iss\":\"" + iss + "\",\"aud\":" + aud + ",\"exp\":" + (NOW.getEpochSecond() + expOffset) + extra + "}";
    }

    private JwtCallerClaimsResolver resolver() {
        return new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options("https://idp", "federation", null, jwks(KEY, "k1")), null, () -> NOW);
    }

    @Test void validTokenYieldsScopeScpAndRoleClaims() throws Exception {
        var r = resolver();
        assertEquals(Set.of("finance.read", "crm.read"), r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"finance.read crm.read\""))));
        assertEquals(Set.of("a", "b", "c"), r.resolveClaims(token(KEY, claims("https://idp", "[\"x\",\"federation\"]", 60, ",\"scp\":[\"a\"],\"roles\":[\"b c\"]"))));
    }

    @Test void rejectsEverythingThatIsNotAFullyValidToken() throws Exception {
        var r = resolver();
        var good = token(KEY, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\""));
        var seg = good.split("\\.");
        assertTrue(r.resolveClaims(null).isEmpty());
        assertTrue(r.resolveClaims("a.b.c").isEmpty());
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"other\"", 60, ",\"scope\":\"x\""))).isEmpty(), "audience");
        assertTrue(r.resolveClaims(token(KEY, claims("https://evil", "\"federation\"", 60, ",\"scope\":\"x\""))).isEmpty(), "issuer");
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", -120, ",\"scope\":\"x\""))).isEmpty(), "expired");
        assertEquals(Set.of("x"), r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", -30, ",\"scope\":\"x\""))), "within clock skew");
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", 600, ",\"nbf\":" + (NOW.getEpochSecond() + 300) + ",\"scope\":\"x\""))).isEmpty(), "not yet valid");
        assertTrue(r.resolveClaims(token(KEY, "{\"iss\":\"https://idp\",\"aud\":\"federation\",\"scope\":\"x\"}")).isEmpty(), "missing exp");
        assertTrue(r.resolveClaims(token(OTHER, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\""))).isEmpty(), "wrong signing key");
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\""), "k1", "none")).isEmpty(), "alg none");
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\""), "k1", "HS256")).isEmpty(), "alg HS256");
        var forged = B64.encodeToString(claims("https://idp", "\"federation\"", 300, ",\"scope\":\"admin\"").getBytes(StandardCharsets.UTF_8));
        assertTrue(r.resolveClaims(seg[0] + "." + forged + "." + seg[2]).isEmpty(), "tampered payload");
        assertTrue(r.resolveClaims(token(KEY, claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\""), "k2", "RS256")).isEmpty(), "unknown kid");
    }

    @Test void refetchesRotatedKeysAtMostOncePerIntervalAndFailsClosedWhenJwksIsDown() throws Exception {
        var served = new AtomicReference<>(jwks(KEY, "k1"));
        var fetches = new AtomicInteger();
        var up = new AtomicReference<>(true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/jwks", ex -> {
            fetches.incrementAndGet();
            var body = served.get().getBytes(StandardCharsets.UTF_8);
            if (!up.get()) { ex.sendResponseHeaders(503, -1); ex.close(); return; }
            ex.sendResponseHeaders(200, body.length);
            try (var out = ex.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var time = new AtomicReference<>(NOW);
            var r = new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options("https://idp", "federation", "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks", null),
                    null, time::get);
            var payload = claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\"");
            assertEquals(Set.of("x"), r.resolveClaims(token(KEY, payload)));
            assertEquals(1, fetches.get());
            assertEquals(Set.of("x"), r.resolveClaims(token(KEY, payload)));
            assertEquals(1, fetches.get(), "known kid is served from cache");

            served.set(jwks(OTHER, "k2"));
            assertTrue(r.resolveClaims(token(OTHER, payload, "k2", "RS256")).isEmpty());
            assertEquals(1, fetches.get(), "unknown kid inside the interval does not refetch");
            time.set(NOW.plusSeconds(31));
            assertEquals(Set.of("x"), r.resolveClaims(token(OTHER, payload, "k2", "RS256")));
            assertEquals(2, fetches.get());

            up.set(false);
            time.set(NOW.plusSeconds(120));
            assertTrue(r.resolveClaims(token(KEY, payload, "k3", "RS256")).isEmpty(), "JWKS outage fails closed");
        } finally { server.stop(0); }
    }

    private static String withTenant(String tenantJson) {
        return claims("https://idp", "\"federation\"", 300, ",\"scope\":\"x\"" + tenantJson);
    }

    @Test void tenantComesFromTheValidatedTokenOnly() throws Exception {
        var r = resolver();
        var ctx = r.resolve(token(KEY, withTenant(",\"tenant_id\":\"acme\"")));
        assertEquals("acme", ctx.tenant());
        assertEquals(Set.of("x"), ctx.claims());
        assertEquals(Set.of("x"), r.resolveClaims(token(KEY, withTenant(",\"tenant_id\":\"acme\""))), "resolveClaims still answers with claims alone");
    }

    @Test void missingEmptyOrNonStringTenantClaimYieldsNoTenantButKeepsClaims() throws Exception {
        var r = resolver();
        for (var extra : new String[] { "", ",\"tenant_id\":\"\"", ",\"tenant_id\":null", ",\"tenant_id\":7", ",\"tenant_id\":true",
                ",\"tenant_id\":[\"acme\"]", ",\"tenant_id\":{\"id\":\"acme\"}" }) {
            var ctx = r.resolve(token(KEY, withTenant(extra)));
            assertNull(ctx.tenant(), "tenant for payload extra: " + extra);
            assertEquals(Set.of("x"), ctx.claims(), "claims for payload extra: " + extra);
        }
    }

    @Test void tenantFromAnInvalidTokenIsNeverTrusted() throws Exception {
        var r = resolver();
        var good = token(KEY, withTenant(",\"tenant_id\":\"acme\""));
        var seg = good.split("\\.");
        var forged = B64.encodeToString(withTenant(",\"tenant_id\":\"victim\"").getBytes(StandardCharsets.UTF_8));
        var tampered = r.resolve(seg[0] + "." + forged + "." + seg[2]);
        assertNull(tampered.tenant());
        assertTrue(tampered.claims().isEmpty());
        var wrongKey = r.resolve(token(OTHER, withTenant(",\"tenant_id\":\"victim\"")));
        assertNull(wrongKey.tenant());
        assertTrue(wrongKey.claims().isEmpty());
        var expired = r.resolve(token(KEY, claims("https://idp", "\"federation\"", -120, ",\"scope\":\"x\",\"tenant_id\":\"victim\"")));
        assertNull(expired.tenant());
        assertNull(r.resolve(null).tenant());
    }

    @Test void tenantClaimNameIsConfigurable() throws Exception {
        var options = new JwtCallerClaimsResolver.Options("https://idp", "federation", null, jwks(KEY, "k1"),
                java.time.Duration.ofMinutes(1), java.time.Duration.ofSeconds(30), "org");
        var r = new JwtCallerClaimsResolver(options, null, () -> NOW);
        var payload = withTenant(",\"org\":\"acme\",\"tenant_id\":\"ignored\"");
        assertEquals("acme", r.resolve(token(KEY, payload)).tenant());
        assertNull(resolver().resolve(token(KEY, withTenant(",\"org\":\"acme\""))).tenant(), "the default claim name is tenant_id, not org");
    }

    @Test void requiresIssuerAudienceAndKeys() {
        assertThrows(IllegalArgumentException.class, () -> new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options("i", "a", null, null)));
        assertThrows(IllegalArgumentException.class, () -> new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options("", "a", null, "{}")));
    }

    @Test void domainHostServesIdpTokensAndRefusesDevelopmentTokens() throws Exception {
        var federation = Definitions.load(java.nio.file.Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());
        var resolver = new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options("https://idp", "federation", null, jwks(KEY, "k1")));
        var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(federation.domain("finance")), resolver);
        try {
            var endpoint = new HttpDomainEndpoint("finance", java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            var exp = Instant.now().getEpochSecond() + 300;
            var idp = token(KEY, "{\"iss\":\"https://idp\",\"aud\":\"federation\",\"exp\":" + exp + ",\"scope\":\"finance.read\",\"tenant_id\":\"dev-tenant\"}");
            assertFalse(endpoint.execute("FindOverdueInvoices", null, "2026-12-11", idp).rows().isEmpty());
            var otherTenant = token(KEY, "{\"iss\":\"https://idp\",\"aud\":\"federation\",\"exp\":" + exp + ",\"scope\":\"finance.read\",\"tenant_id\":\"other-tenant\"}");
            assertEquals(Set.of("CUST-2001"), endpoint.execute("FindOverdueInvoices", null, "2026-12-11", otherTenant).rows().stream()
                    .map(MemoryDomain.Row::identity).collect(java.util.stream.Collectors.toSet()), "the token's tenant selects the data");
            var noTenant = token(KEY, "{\"iss\":\"https://idp\",\"aud\":\"federation\",\"exp\":" + exp + ",\"scope\":\"finance.read\"}");
            assertThrows(DomainAccessDeniedException.class, () -> endpoint.execute("FindOverdueInvoices", null, "2026-12-11", noTenant), "a valid token without a tenant reads nothing");
            var noClaim = token(KEY, "{\"iss\":\"https://idp\",\"aud\":\"federation\",\"exp\":" + exp + ",\"scope\":\"crm.read\"}");
            assertThrows(RuntimeException.class, () -> endpoint.execute("FindOverdueInvoices", null, "2026-12-11", noClaim));
            var dev = federation.callerByName("analyst").token();
            assertThrows(RuntimeException.class, () -> endpoint.execute("FindOverdueInvoices", null, "2026-12-11", dev));
        } finally { server.stop(0); }
    }
}
