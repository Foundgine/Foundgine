package com.foundgine.federation;

import com.foundgine.workflow.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JDK HTTP host for one independently secured domain. Production callers inject their IdP-backed resolver. */
public final class DomainHttpHost {
    private DomainHttpHost() {}

    public static HttpServer start(InetSocketAddress address, MemoryDomain provider, CallerClaimsResolver callerResolver) throws IOException {
        var server = HttpServer.create(address, 0);
        server.createContext("/", exchange -> handle(exchange, provider, callerResolver));
        server.start();
        return server;
    }

    private static void handle(HttpExchange exchange, MemoryDomain provider, CallerClaimsResolver callerResolver) throws IOException {
        try {
            var path = exchange.getRequestURI().getPath();
            if (path.equals("/.well-known/foundgine/domain-metadata") && exchange.getRequestMethod().equals("GET")) {
                write(exchange, 200, com.foundgine.workflow.IntentDomainMetadata.toMap(Definitions.metadata(provider.definition())));
                return;
            }
            if (path.equals("/.well-known/foundgine/federation-domain-metadata") && exchange.getRequestMethod().equals("GET")) {
                var metadata = provider.metadata();
                var caps = new LinkedHashMap<String, Object>();
                metadata.capabilities().forEach(caps::put);
                write(exchange, 200, Map.of("domain", metadata.domain(), "version", metadata.version(), "fingerprint", metadata.fingerprint(), "models", metadata.models(), "capabilities", caps));
                return;
            }
            var prefix = "/capabilities/";
            var suffix = path.endsWith("/query") ? "/query" : "/execute";
            if (exchange.getRequestMethod().equals("POST") && path.startsWith(prefix) && path.endsWith(suffix)) {
                var capability = java.net.URLDecoder.decode(path.substring(prefix.length(), path.length() - suffix.length()), StandardCharsets.UTF_8);
                @SuppressWarnings("unchecked") var request = (Map<String, Object>) Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var identities = request.get("identities") == null ? null : ((List<?>) request.get("identities")).stream().map(String.class::cast).toList();
                var asOf = (String) request.get("asOf");
                var authorization = exchange.getRequestHeaders().getFirst("Authorization");
                var token = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7) ? authorization.substring(7).trim() : null;
                var limit = request.get("limit") == null ? null : ((Number) request.get("limit")).intValue();
                var filters = request.get("filters") == null ? List.<RecordFilters.FieldFilter>of() : ((List<?>) request.get("filters")).stream()
                        .map(x -> (Map<?, ?>) x).map(x -> new RecordFilters.FieldFilter((String) x.get("field"), (String) x.get("op"),
                                x.get("values") == null ? null : ((List<?>) x.get("values")).stream().map(v -> (String) v).toList())).toList();
                var response = provider.execute(capability, identities, asOf, callerResolver.resolve(token), (String) request.get("after"), limit, filters);
                var rows = new ArrayList<Map<String, Object>>();
                for (var row : response.rows()) rows.add(Map.of("identity", row.identity(), "values", row.values()));
                var body = new LinkedHashMap<String, Object>(Map.of("domain", response.domain(), "capability", response.capability(), "fingerprint", response.fingerprint(), "rows", rows));
                if (response.recognised() != null) body.put("recognised", response.recognised());
                write(exchange, 200, body);
                return;
            }
            write(exchange, 404, Map.of("error", "Unknown Federation domain route."));
        } catch (DomainAccessDeniedException e) { write(exchange, 403, Map.of("error", e.getMessage())); }
        catch (IllegalArgumentException e) { write(exchange, 400, Map.of("error", e.getMessage())); }
        catch (RuntimeException e) { write(exchange, 500, Map.of("error", "Domain execution failed.")); }
    }

    private static void write(HttpExchange exchange, int status, Object value) throws IOException {
        var bytes = Json.canonical(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
