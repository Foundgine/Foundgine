package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Loopback-server tests; the JSON decoder is a tiny test-only stand-in for the host's real decoder. */
class FoundgineYamlHttpApiSourceTest {
    private final List<String> seenAuth = new ArrayList<>();
    private final List<String> seenUri = new ArrayList<>();
    private HttpServer server;
    private String base;
    private FoundgineYamlHttpApiSource source;
    private ApiDomainMetadata domain;
    private final AuthenticationMetadata auth = new AuthenticationMetadata("crm-oauth", "oauth2", "secrets/crm-oauth");

    private static Object decode(String s) {
        s = s.strip();
        if (s.startsWith("[")) {
            List<Object> l = new ArrayList<>();
            for (String p : s.substring(1, s.length() - 1).split("(?<=\\}),")) if (!p.isBlank()) l.add(decode(p));
            return l;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (String p : s.substring(1, s.length() - 1).split(",")) {
            String[] kv = p.split(":", 2);
            m.put(kv[0].replace("\"", "").strip(), kv[1].replace("\"", "").strip());
        }
        return m;
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/customers", ex -> {
            seenAuth.add(ex.getRequestHeaders().getFirst("Authorization"));
            seenUri.add(ex.getRequestURI().toString());
            String path = ex.getRequestURI().getPath();
            byte[] body = new byte[0];
            int code = 200;
            if (path.equals("/customers/redir")) { ex.getResponseHeaders().add("Location", "http://evil.example/x"); code = 302; }
            else if (path.equals("/customers/missing")) { code = 404; body = "{}".getBytes(); }
            else if (path.equals("/customers")) body = "[{\"Id\":\"1\"},{\"Id\":\"2\"}]".getBytes();
            else body = ("{\"Id\":\"" + path.substring("/customers/".length()) + "\"}").getBytes();
            ex.sendResponseHeaders(code, code == 302 ? -1 : body.length);
            if (code != 302) ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        domain = new ApiDomainMetadata("crm", "config:crm.base-url", "crm-oauth", List.of(
                new ApiEndpointMetadata("get-customer", "GET", "/customers/{id}", Map.of(), Map.of(), null, null, "5s", null, null),
                new ApiEndpointMetadata("list", "GET", "/customers", Map.of("name", "{n}"), Map.of(), null, null, null, null, null),
                new ApiEndpointMetadata("create", "POST", "/customers", Map.of(), Map.of(), null, null, null, null, null)));
        source = new FoundgineYamlHttpApiSource(domain, ref -> base, auth,
                x -> new FoundgineYamlResolvedCredential("oauth2", "s3cret"), FoundgineYamlHttpApiSourceTest::decode);
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void readsRowsWithTemplatesEncodingAndBearerCredential() {
        assertEquals("abc", source.read("get-customer", Map.of("id", "abc")).get(0).get("Id"));
        assertEquals("Bearer s3cret", seenAuth.get(0));
        assertEquals(2, source.read("list", Map.of("n", "a b&c")).size());
        assertTrue(seenUri.get(1).endsWith("?name=a%20b%26c"));
        source.read("get-customer", Map.of("id", "a/../b"));
        assertTrue(seenUri.get(2).contains("a%2F..%2Fb"));
        // Cross-language parity: booleans render lower-case.
        assertEquals("true", source.read("get-customer", Map.of("id", true)).get(0).get("Id"));
    }

    @Test
    void failsClosedOnBadInputsStatusesAndRedirects() {
        assertThrows(IllegalStateException.class, () -> source.read("get-customer", Map.of()));
        assertThrows(IllegalStateException.class, () -> source.read("create", Map.of()));
        assertTrue(assertThrows(IllegalStateException.class, () -> source.read("get-customer", Map.of("id", "missing")))
                .getMessage().contains("404"));
        assertTrue(assertThrows(IllegalStateException.class, () -> source.read("get-customer", Map.of("id", "redir")))
                .getMessage().contains("302"));
        assertThrows(IllegalArgumentException.class, () -> source.read("nope", Map.of()));
    }

    @Test
    void rejectsRemotePlainHttpAndUnresolvedCredentials() {
        assertThrows(IllegalStateException.class, () -> new FoundgineYamlHttpApiSource(domain, r -> "http://example.com",
                auth, x -> null, FoundgineYamlHttpApiSourceTest::decode));
        var noCredential = new FoundgineYamlHttpApiSource(domain, r -> base, auth, x -> null, FoundgineYamlHttpApiSourceTest::decode);
        assertThrows(IllegalStateException.class, () -> noCredential.read("get-customer", Map.of("id", "1")));
    }
}
