package com.foundgine.federation;

import com.foundgine.federation.mutation.HttpStepPort;
import com.foundgine.federation.sync.MutationStore;
import com.foundgine.federation.sync.OwnerStore;
import com.foundgine.federation.sync.PlanException;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;

/** Write API of one owning service: entity change + outbox event in one transaction. */
public final class OwnerApiHost {
    private static final int MAX_BODY = 64 * 1024;

    private record Reply(int status, Map<String, Object> body) {}

    private OwnerApiHost() {}

    public static HttpServer start(InetSocketAddress address, SyncPlan plan, String serviceId, String jdbcUrl,
                                   CallerClaimsResolver resolver) throws IOException {
        var server = HttpServer.create(address, 0);
        var domain = serviceId.substring(0, serviceId.lastIndexOf("-api"));
        server.createContext("/api/", exchange -> handle(exchange, plan, serviceId, domain, jdbcUrl, resolver));
        server.start();
        return server;
    }

    private static void handle(HttpExchange exchange, SyncPlan plan, String serviceId, String domain, String jdbcUrl,
                               CallerClaimsResolver resolver) throws IOException {
        try (exchange) {
            Reply reply;
            try {
                reply = route(exchange, plan, serviceId, domain, jdbcUrl, resolver);
            } catch (MutationStore.Conflict error) {
                reply = new Reply(409, Map.of("error", error.getMessage()));
            } catch (IllegalArgumentException | PlanException error) {
                reply = new Reply(400, Map.of("error", String.valueOf(error.getMessage())));
            } catch (SQLException | RuntimeException error) {
                System.err.println(serviceId + ": " + error);
                reply = new Reply(500, Map.of("error", "write failed"));
            }
            if (reply.body() == null) {
                exchange.sendResponseHeaders(reply.status(), -1);
                return;
            }
            var bytes = Json.canonical(reply.body()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static Reply route(HttpExchange exchange, SyncPlan plan, String serviceId, String domain, String jdbcUrl,
                               CallerClaimsResolver resolver) throws IOException, SQLException {
        // The tenant and claims come only from the verified credential, never from the request.
        var header = exchange.getRequestHeaders().getFirst("Authorization");
        var caller = resolver.resolve(header != null && header.startsWith("Bearer ") ? header.substring(7) : null);
        if (caller.tenant() == null || !caller.claims().contains(domain + ".write"))
            return new Reply(403, Map.of("error", "access denied"));

        var method = exchange.getRequestMethod();
        var parts = exchange.getRequestURI().getPath().substring("/api/".length()).split("/", -1);
        var correlation = exchange.getRequestHeaders().getFirst("X-Correlation-Id");
        var tenant = caller.tenant();

        if (method.equals("POST") && parts.length == 1 && parts[0].equals("snapshot"))
            return write(jdbcUrl, plan, serviceId, (store, t) ->
                    new Reply(200, Map.of("snapshot", store.snapshot(null, correlation, t))), tenant);

        if (method.equals("POST") && parts.length == 2 && parts[0].equals("mutations")) {
            // The saga worker states whose behalf it acts on; its own credential must be for that tenant.
            if (!tenant.equals(exchange.getRequestHeaders().getFirst(HttpStepPort.TENANT_HEADER)))
                return new Reply(403, Map.of("error", "credential is not for the requested tenant"));
            var bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) return new Reply(413, Map.of("error", "body too large"));
            var body = SyncPlan.map(Json.parse(new String(bytes, StandardCharsets.UTF_8)));
            if (body == null) throw new IllegalArgumentException("body must be a JSON object");
            var mutationId = SyncPlan.str(body, "mutationId");
            var stepId = SyncPlan.str(body, "stepId");
            try (Connection connection = DriverManager.getConnection(jdbcUrl)) {
                var store = new MutationStore(plan, serviceId, connection, serviceId + "-" + ProcessHandle.current().pid());
                if (parts[1].equals("apply")) {
                    var data = SyncPlan.map(body.get("data"));
                    if (data == null) throw new IllegalArgumentException("data must be a JSON object");
                    var applied = store.apply(mutationId, stepId, SyncPlan.str(body, "model"), data, tenant);
                    return new Reply(200, Map.of("status", "applied", "eventId", applied.eventId(), "version", applied.version()));
                }
                if (parts[1].equals("compensate"))
                    return new Reply(200, Map.of("status", store.compensate(mutationId, stepId, tenant) ? "compensated" : "nothing_to_compensate"));
            }
        }

        if (method.equals("PUT") && parts.length == 1) {
            var bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) return new Reply(413, Map.of("error", "body too large"));
            if (!(Json.parse(new String(bytes, StandardCharsets.UTF_8)) instanceof Map<?, ?> body))
                throw new IllegalArgumentException("body must be a JSON object");
            var data = new LinkedHashMap<String, Object>();
            body.forEach((key, value) -> data.put(String.valueOf(key), value));
            return write(jdbcUrl, plan, serviceId, (store, t) -> {
                var event = store.upsert(parts[0], data, correlation, t);
                return event == null ? new Reply(204, null) : new Reply(200, Map.of("eventId", event.get("id")));
            }, tenant);
        }

        if (method.equals("DELETE") && parts.length == 2) {
            var table = plan.table(plan.modelId(plan.service(serviceId), parts[0]));
            var keys = SyncPlan.strings(table.get("key"));
            if (keys.size() != 1) throw new IllegalArgumentException(parts[0] + " has a composite key; delete is not supported.");
            return write(jdbcUrl, plan, serviceId, (store, t) -> {
                var event = store.delete(parts[0], Map.of(keys.get(0), parts[1]), correlation, t);
                return event == null ? new Reply(404, Map.of("error", "not found")) : new Reply(200, Map.of("eventId", event.get("id")));
            }, tenant);
        }

        return new Reply(404, Map.of("error", "unknown route"));
    }

    private static Reply write(String jdbcUrl, SyncPlan plan, String serviceId, BiFunction<OwnerStore, String, Reply> action,
                               String tenant) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl)) {
            return action.apply(new OwnerStore(plan, serviceId, connection, serviceId + "-" + ProcessHandle.current().pid()), tenant);
        }
    }
}
