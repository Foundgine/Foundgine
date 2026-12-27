package com.foundgine.extensions.temporal;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.SecurityWarrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrantConstraints;
import com.foundgine.extensions.temporal.activities.FoundgineOperationActivities;
import com.foundgine.extensions.temporal.configuration.FoundgineTemporalOptions;
import com.foundgine.extensions.temporal.graphql.FoundgineTemporalGraphQL;
import com.foundgine.extensions.temporal.hosting.FoundgineProcessCatalog;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStarter;
import com.foundgine.extensions.temporal.hosting.InProcessFoundgineWorkflowEngine;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FoundgineTemporalGraphQLTest {
    private static SecurityExecutionContext context(String subject, String tenant) {
        var warrant = SecurityWarrant.ofDefaults(UUID.randomUUID().toString(), "issuer", subject, "foundgine",
                List.of(), SecurityWarrantConstraints.UNRESTRICTED, Instant.now(), Instant.now().plusSeconds(60),
                "nonce", "key", null, new byte[0]);
        return new SecurityExecutionContext(warrant, subject, "foundgine", tenant, tenant);
    }

    private static String post(GatewayHttpRoute route, String query) throws Exception {
        var body = new ByteArrayOutputStream();
        var response = new GatewayHttpResponse() {
            @Override public void status(int code) { }
            @Override public void header(String name, String value) { }
            @Override public boolean isCommitted() { return body.size() > 0; }
            @Override public OutputStream body() { return body; }
        };
        var json = "{\"query\":\"" + query.replace("\"", "\\\"") + "\"}";
        route.handler().handle(GatewayHttpRequest.builder("POST", "/graphql/workflows")
                .body(json.getBytes(StandardCharsets.UTF_8)).build(), response);
        return body.toString(StandardCharsets.UTF_8);
    }

    @Test
    void theSchemaHidesDecisionsAndRefusalsAreSafeErrors() throws Exception {
        var activities = new FoundgineOperationActivities(List.of(), (tenant, initiator, token) -> context(initiator, tenant));
        try (var engine = new InProcessFoundgineWorkflowEngine(activities)) {
            var starter = new FoundgineWorkflowStarter(engine, new FoundgineProcessCatalog(), new FoundgineTemporalOptions());
            var route = FoundgineTemporalGraphQL.route("/graphql/workflows", starter, engine,
                    () -> context("alice", "t1"), 1024, null);
            var status = "{ workflowStatus(process: \"order\", businessKey: \"k1\") { workflowId } }";
            var decide = "mutation { decideWorkflow(process: \"order\", businessKey: \"k1\", step: \"s\", approved: true) }";

            assertTrue(route.requireAuthorization());
            assertTrue(post(route, status).contains("Workflow not found."));
            assertTrue(post(route, decide).contains("errors"));
            var anonymous = FoundgineTemporalGraphQL.route("/graphql/workflows", starter, engine, () -> null, 1024, null);
            assertTrue(post(anonymous, status).contains("authenticated caller"));
        }
    }
}
