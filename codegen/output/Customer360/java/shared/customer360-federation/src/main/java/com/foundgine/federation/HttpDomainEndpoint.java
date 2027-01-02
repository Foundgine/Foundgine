package com.foundgine.federation;

import com.foundgine.workflow.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Remote HTTP adapter. Forwards the original bearer token; it never creates or upgrades caller claims. */
public final class HttpDomainEndpoint implements DomainEndpoint {
    private final String domain;
    private final URI baseUri;
    private final HttpClient client;

    public HttpDomainEndpoint(String domain, URI baseUri) { this(domain, baseUri, HttpClient.newHttpClient()); }
    public HttpDomainEndpoint(String domain, URI baseUri, HttpClient client) {
        if (domain == null || domain.isBlank()) throw new IllegalArgumentException("domain is required");
        this.domain = domain;
        this.baseUri = baseUri;
        this.client = client;
    }
    @Override public String domain() { return domain; }

    @Override public DomainMetadata metadata() {
        var response = send(HttpRequest.newBuilder(resolve("/.well-known/foundgine/federation-domain-metadata")).GET().build());
        var json = object(response.body());
        var models = strings(json.get("models"));
        var capabilities = new LinkedHashMap<String, List<String>>();
        object(json.get("capabilities")).forEach((k, v) -> capabilities.put(k, strings(v)));
        return new DomainMetadata(string(json, "domain"), string(json, "version"), string(json, "fingerprint"), models, Map.copyOf(capabilities));
    }

    @Override public MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken) {
        var body = new LinkedHashMap<String, Object>();
        body.put("identities", identities);
        body.put("asOf", asOf);
        return send(capability, body, bearerToken);
    }

    @Override public MemoryDomain.Response executePage(String capability, String asOf, String bearerToken, String after, int limit) {
        var body = new LinkedHashMap<String, Object>();
        body.put("asOf", asOf);
        body.put("after", after);
        body.put("limit", limit);
        return send(capability, body, bearerToken);
    }

    @Override public MemoryDomain.Response executeFiltered(String capability, String asOf, String bearerToken, String after, int limit,
                                                           List<RecordFilters.FieldFilter> filters) {
        var body = new LinkedHashMap<String, Object>();
        body.put("asOf", asOf);
        body.put("after", after);
        body.put("limit", limit);
        body.put("filters", filters.stream().map(f -> Map.of("field", f.field(), "op", f.op(), "values", f.values())).toList());
        return send(capability, body, bearerToken);
    }

    private MemoryDomain.Response send(String capability, Map<String, Object> body, String bearerToken) {
        var builder = HttpRequest.newBuilder(resolve("/capabilities/" + encodePath(capability) + (body.containsKey("filters") ? "/query" : "/execute")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.canonical(body), StandardCharsets.UTF_8));
        if (bearerToken != null && !bearerToken.isBlank()) builder.header("Authorization", "Bearer " + bearerToken);
        var response = send(builder.build());
        var json = object(response.body());
        var rows = new ArrayList<MemoryDomain.Row>();
        for (var raw : list(json.get("rows"))) {
            var row = object(raw);
            rows.add(new MemoryDomain.Row(string(row, "identity"), object(row.get("values"))));
        }
        return new MemoryDomain.Response(string(json, "domain"), string(json, "capability"), string(json, "fingerprint"), List.copyOf(rows),
                json.get("recognised") == null ? null : strings(json.get("recognised")));
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 403) throw new DomainAccessDeniedException(error(response.body()));
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new IllegalStateException("Federation domain HTTP " + response.statusCode() + ": " + error(response.body()));
            return response;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Interrupted calling domain " + domain, e); }
        catch (IOException e) { throw new IllegalStateException("Cannot reach federation domain " + domain, e); }
    }
    private URI resolve(String path) { return baseUri.resolve(path); }
    private static String encodePath(String value) { return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static String error(String body) { try { return string(object(body), "error"); } catch (RuntimeException ignored) { return body; } }
    private static String string(Map<String, Object> map, String key) { var v = map.get(key); if (!(v instanceof String s)) throw new IllegalStateException("Invalid domain response: " + key); return s; }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object value) { if (!(value instanceof Map<?, ?>)) throw new IllegalStateException("Expected JSON object"); return (Map<String, Object>) value; }
    private static Map<String, Object> object(String value) { return object(Json.parse(value)); }
    @SuppressWarnings("unchecked") private static List<Object> list(Object value) { if (!(value instanceof List<?>)) throw new IllegalStateException("Expected JSON array"); return (List<Object>) value; }
    private static List<String> strings(Object value) { return list(value).stream().map(String.class::cast).toList(); }
}
