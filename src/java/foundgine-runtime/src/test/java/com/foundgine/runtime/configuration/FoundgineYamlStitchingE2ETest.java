package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.*;
import com.foundgine.runtime.IFoundgineExecutor;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;

/**
 * Multi-source proof at the
 * configuration level: the YAML in stitching/customer-orders.yaml is compiled, a Customer comes from a loopback HTTP
 * API source, its Orders come from a DB-style segment, and the two are stitched under separate warrants.
 * It uses fake per-segment executors rather than a real FoundgineEngine; the engine-level proof is still to do.
 */
class FoundgineYamlStitchingE2ETest {
    private static final UUID ADA = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static String read(String name) throws IOException {
        try (InputStream stream = FoundgineYamlStitchingE2ETest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(stream, "Missing fixture " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static SecurityExecutionContext security(String id) {
        return new SecurityExecutionContext(SecurityWarrant.ofDefaults(id, "iss", "sub", "aud", List.of(),
                SecurityWarrantConstraints.UNRESTRICTED, Instant.now(), Instant.now().plusSeconds(60), id + "-nonce",
                "k", null, new byte[0]), "sub", "aud");
    }

    private static IFoundgineExecutor executor(java.util.function.Supplier<List<Map<String, Object>>> rows) {
        return new IFoundgineExecutor() {
            public CompletionStage<ExecutionResult> executeAsync(SemanticRequest r, ExecutionContext c, CancellationToken t) {
                List<ExecutionRow> out = new ArrayList<>();
                for (Map<String, Object> row : rows.get()) out.add(new ExecutionRow(row));
                return CompletableFuture.completedFuture(new ExecutionResult(out));
            }
            public CompletionStage<ExecutionResult> executeAsync(ReadIntent i, ExecutionContext c, CancellationToken t) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @Test
    @SuppressWarnings("unchecked")
    void apiCustomerAndDbOrdersStitchUnderSeparateWarrants() throws Exception {
        IntegrationMetadata metadata = FoundgineYamlIntegrationCompiler.registerMetadata(
                FoundgineYamlConfigurationCompiler.compile(read("stitching/customer-orders.yaml")), new MetadataRegistry(), null);
        var projector = new FoundgineYamlMappingProjector(metadata, id -> null);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/customers/", ex -> {
            byte[] body = ("{\"Id\":\"" + ADA + "\",\"fullName\":\"Ada Lovelace\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var domain = metadata.apiDomains().stream().filter(x -> x.id().equals("crm")).findFirst().orElseThrow();
            var auth = metadata.authentication().stream().filter(x -> x.id().equals("crm-oauth")).findFirst().orElseThrow();
            var api = new FoundgineYamlHttpApiSource(domain, ref -> base, auth,
                    x -> new FoundgineYamlResolvedCredential("oauth2", "s3cret"),
                    body -> { try { return new ObjectMapper().readValue(body, Object.class); }
                              catch (IOException e) { throw new IllegalStateException(e); } });

            var orders = List.<Map<String, Object>>of(
                    new HashMap<>(Map.of("Id", "aaaaaaaa-0000-0000-0000-000000000001", "CustomerId", ADA.toString(), "Total", "10.50")),
                    new HashMap<>(Map.of("Id", "aaaaaaaa-0000-0000-0000-000000000002", "CustomerId", ADA.toString(), "Total", "4")));
            var stitched = new FoundgineYamlStitchedExecutor(metadata, projector,
                    executor(() -> api.read("get-customer", projector.buildRequest(Map.of("Id", ADA.toString())))),
                    executor(() -> orders));

            var result = stitched.executeAsync("Customer", "v1", "Orders",
                    new SemanticRequest(EntityId.create("Customer"), List.of(), null, security("w-customer")),
                    keys -> new SemanticRequest(EntityId.create("Order"), List.of(), null, security("w-order")),
                    null, null).toCompletableFuture().get();

            assertEquals(1, result.size());
            assertEquals("Ada Lovelace", result.get(0).get("Name"));
            assertEquals(ADA, result.get(0).get("Id"));
            var attached = (List<Map<String, Object>>) result.get(0).get("Orders");
            assertEquals(2, attached.size());
            assertEquals(new java.math.BigDecimal("10.50"), attached.get(0).get("Total"));
        } finally {
            server.stop(0);
        }
    }
}
