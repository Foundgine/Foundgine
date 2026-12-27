package com.foundgine.extensions.graphql.http;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.providers.gateway.http.GatewayHttpAuthorizer;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import com.foundgine.providers.gateway.http.GatewayHttpRouter;
import com.foundgine.providers.tools.intent.FoundgineOpenIntent;
import com.foundgine.runtime.FoundgineIntentResult;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class FoundgineIntentGraphQLTest {
    private static final FoundgineOpenIntent<String> INTENTS = new FoundgineOpenIntent<>(
            (request, caller, cancellation) -> CompletableFuture.completedFuture(
                    FoundgineIntentResult.success(Map.of("caller", caller))),
            json -> { throw new IllegalArgumentException("bad"); });

    @Test
    void mutationFieldExistsOnlyWithADispatcherAndTakesAnObject() {
        var body = "{\"query\":\"mutation { foundgineMutation(mutation: {tool: \\\"x\\\"}) }\"}";

        var readOnly = post(FoundgineIntentGraphQL.route("/graphql", INTENTS, request -> "alice"), body);
        assertTrue(readOnly.contains("errors"), readOnly);

        var route = FoundgineIntentGraphQL.route("/graphql", INTENTS, request -> "alice",
                (json, caller, id) -> CompletableFuture.completedFuture(
                        FoundgineIntentResult.success(Map.of("json", json, "caller", caller))));
        var reply = post(route, body);
        assertTrue(reply.contains("alice") && reply.contains("tool") && !reply.contains("errors"), reply);
    }

    @Test
    void mutationWithoutACallerNeverReachesTheDispatcher() {
        var route = FoundgineIntentGraphQL.<String>route("/graphql", INTENTS, request -> null,
                (json, caller, id) -> { throw new AssertionError("dispatched"); });
        var reply = post(route, "{\"query\":\"mutation { foundgineMutation(mutation: {}) }\"}");
        assertTrue(reply.contains("unauthenticated"), reply);
    }

    private static String post(GatewayHttpRoute route, String body) {
        var out = new ByteArrayOutputStream();
        var router = new GatewayHttpRouter(List.of(route), request -> GatewayHttpAuthorizer.Decision.ALLOWED);
        router.dispatch(
                GatewayHttpRequest.builder("POST", "/graphql").body(body.getBytes(StandardCharsets.UTF_8)).build(),
                new GatewayHttpResponse() {
                    @Override public void status(int code) {}
                    @Override public void header(String name, String value) {}
                    @Override public boolean isCommitted() { return out.size() > 0; }
                    @Override public OutputStream body() { return out; }
                });
        return out.toString(StandardCharsets.UTF_8);
    }
}
