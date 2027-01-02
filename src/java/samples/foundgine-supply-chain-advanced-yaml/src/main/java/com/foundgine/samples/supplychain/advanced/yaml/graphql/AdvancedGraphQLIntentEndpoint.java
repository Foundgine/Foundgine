package com.foundgine.samples.supplychain.advanced.yaml.graphql;

import com.foundgine.extensions.graphql.http.FoundgineIntentGraphQL;
import com.foundgine.providers.gateway.http.GatewayHttpAuthorizer;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpRouter;
import com.foundgine.providers.tools.intent.FoundgineOpenIntent;
import com.foundgine.samples.supplychain.advanced.yaml.intent.IntentCaller;
import com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedIntentEndpoint;
import com.foundgine.samples.supplychain.advanced.yaml.mcp.GatewayHttpHandlerAdapter;
import com.sun.net.httpserver.HttpServer;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Mounts the library's {@link FoundgineIntentGraphQL} route on the sample's JDK {@code HttpServer}, with the caller
 * taken from the same demo headers as HTTP and MCP. An unknown tenant or role is refused with 403.
 */
public final class AdvancedGraphQLIntentEndpoint {
    public static final String PATH = "/graphql";

    private final AdvancedIntentEndpoint intents;
    private final GatewayHttpHandlerAdapter adapter;

    public AdvancedGraphQLIntentEndpoint(AdvancedIntentEndpoint intents) {
        this.intents = Objects.requireNonNull(intents, "intents");
        var openIntent = new FoundgineOpenIntent<IntentCaller>(intents.handler(), intents::parseIntent);
        var route = FoundgineIntentGraphQL.route(PATH, openIntent, this::caller,
                (json, caller, correlationId) ->
                        CompletableFuture.completedFuture(intents.invokeMutation(caller, json, correlationId)));
        this.adapter = new GatewayHttpHandlerAdapter(new GatewayHttpRouter(List.of(route), request -> {
            try {
                caller(request);
                return GatewayHttpAuthorizer.Decision.ALLOWED;
            } catch (SecurityException denied) {
                return GatewayHttpAuthorizer.Decision.FORBIDDEN;
            }
        }));
    }

    public void register(HttpServer server) {
        server.createContext(PATH, adapter);
    }

    private IntentCaller caller(GatewayHttpRequest request) {
        return IntentCaller.resolve(
                request.header(IntentCaller.TENANT_HEADER),
                request.header(IntentCaller.ROLE_HEADER),
                request.header(IntentCaller.USER_HEADER),
                intents.knownTenants());
    }
}
