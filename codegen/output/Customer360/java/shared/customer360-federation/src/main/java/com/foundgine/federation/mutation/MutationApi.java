package com.foundgine.federation.mutation;

import com.foundgine.federation.CallerClaimsResolver;
import com.foundgine.workflow.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one mutation endpoint: {@code POST /api/mutations} takes any declared mutation by name or intent, and
 * {@code GET /api/mutations/{id}} reports it. Tenant and claims come only from the verified credential.
 */
public final class MutationApi {
    private static final int MAX_BODY = 256 * 1024;

    private record Reply(int status, Map<String, Object> body) {}

    private MutationApi() {}

    public static HttpServer start(InetSocketAddress address, MutationPlan plan, CallerClaimsResolver resolver, MutationRunner runner)
            throws IOException {
        var server = HttpServer.create(address, 0);
        server.createContext("/api/mutations", exchange -> handle(exchange, plan, resolver, runner));
        server.start();
        return server;
    }

    private static void handle(HttpExchange exchange, MutationPlan plan, CallerClaimsResolver resolver, MutationRunner runner)
            throws IOException {
        try (exchange) {
            Reply reply;
            try {
                reply = route(exchange, plan, resolver, runner);
            } catch (IllegalArgumentException error) {
                reply = new Reply(400, Map.of("error", String.valueOf(error.getMessage())));
            } catch (RuntimeException error) {
                System.err.println("mutations: " + error);
                reply = new Reply(503, Map.of("error", "mutation service unavailable; retry with the same mutationId"));
            }
            var bytes = Json.canonical(reply.body()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static Reply route(HttpExchange exchange, MutationPlan plan, CallerClaimsResolver resolver, MutationRunner runner)
            throws IOException {
        var header = exchange.getRequestHeaders().getFirst("Authorization");
        var caller = resolver.resolve(header != null && header.startsWith("Bearer ") ? header.substring(7) : null);
        if (caller.tenant() == null) return new Reply(403, Map.of("error", "access denied"));
        var path = exchange.getRequestURI().getPath();
        var method = exchange.getRequestMethod();

        if (method.equals("GET") && path.startsWith("/api/mutations/")) {
            var status = runner.status(caller.tenant(), path.substring("/api/mutations/".length()));
            return status == null ? new Reply(404, Map.of("error", "not found")) : new Reply(200, status);
        }
        if (!method.equals("POST") || !path.equals("/api/mutations")) return new Reply(404, Map.of("error", "unknown route"));

        var bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) return new Reply(413, Map.of("error", "body too large"));
        if (!(Json.parse(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> body))
            throw new IllegalArgumentException("body must be a JSON object");
        var request = new LinkedHashMap<String, Object>();
        body.forEach((k, v) -> request.put(String.valueOf(k), v));

        var prepared = MutationPlanner.prepare(plan, request, caller.claims());
        if (!prepared.planned()) {
            var code = switch (prepared.status()) { case "DENIED" -> 403; case "INVALID" -> 400; default -> 422; };
            return new Reply(code, Map.of("status", prepared.status(), "error", prepared.message()));
        }
        if (!runner.start(caller.tenant(), prepared))
            return new Reply(409, Map.of("error", "mutationId was already used for a different request"));
        return new Reply(202, Map.of("mutationId", prepared.mutationId(), "mutation", prepared.mutation(), "status", "ACCEPTED"));
    }
}
