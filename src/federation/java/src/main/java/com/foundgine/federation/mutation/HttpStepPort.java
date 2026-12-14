package com.foundgine.federation.mutation;

import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Calls the owner write APIs with the worker's credential. The owner derives the tenant from that credential and refuses the
 * call when it differs from the submitter's, so a worker can never write into another tenant.
 */
public final class HttpStepPort implements StepPort {
    public static final String TENANT_HEADER = "X-Foundgine-Tenant";

    private final Map<String, URI> owners;
    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public HttpStepPort(Map<String, URI> owners, String token) {
        this.owners = Map.copyOf(owners);
        this.token = token;
    }

    @Override
    public String apply(String tenant, String mutationId, Step step) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", mutationId);
        body.put("stepId", step.id());
        body.put("model", step.model());
        body.put("data", step.data());
        return String.valueOf(post(tenant, step, "/api/mutations/apply", body).get("eventId"));
    }

    @Override
    public boolean compensate(String tenant, String mutationId, Step step) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", mutationId);
        body.put("stepId", step.id());
        return "compensated".equals(post(tenant, step, "/api/mutations/compensate", body).get("status"));
    }

    private Map<String, Object> post(String tenant, Step step, String path, Map<String, Object> body) {
        var owner = owners.get(step.service());
        if (owner == null) throw new StepRejectedException("no endpoint is configured for " + step.service());
        var request = HttpRequest.newBuilder(owner.resolve(path)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token).header(TENANT_HEADER, tenant).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.canonical(body))).build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            var status = response.statusCode();
            if (status == 200) return SyncPlan.map(Json.parse(response.body()));
            var reason = step.service() + " answered HTTP " + status + " " + response.body();
            if (status / 100 == 4) throw new StepRejectedException(reason);
            throw new IllegalStateException(reason); // transient: retried by the caller
        } catch (IOException e) {
            throw new UncheckedIOException(step.service() + " is unreachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }
}
