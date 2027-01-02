package com.foundgine.samples.supplychain.advanced.yaml.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.foundgine.samples.supplychain.advanced.yaml.intent.IntentCaller;
import com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainIntentService;
import com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainRuntimeIntentHandler;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.providers.gateway.http.GatewayHttpAuthorizer;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpRouter;
import com.foundgine.providers.tools.intent.FoundgineIntentHttpRoutes;
import com.foundgine.providers.tools.intent.FoundgineOpenIntent;
import com.foundgine.providers.tools.mcp.FoundgineIntentMcpTools;
import com.foundgine.providers.tools.mcp.FoundgineMcpServer;
import com.foundgine.runtime.FoundgineIntentOutcome;
import com.foundgine.runtime.FoundgineIntentResult;
import com.foundgine.runtime.IFoundgineIntentHandler;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.util.Objects;
import java.util.function.BiFunction;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * HTTP and MCP transport surface for the canonical intent boundary ({@link SupplyChainIntentService}).
 *
 * <p>The body of {@code POST /intent} is the canonical read intent itself (see
 * {@code JsonReadIntentAdapter}). {@code POST /intent/mutation} accepts the sample's typed command
 * JSON and dispatches it through the same runtime handler. The JSON example below is a read request:
 *
 * <pre>{@code
 * {"rootEntity":"Supplier",
 *  "selections":[{"field":"Name"},{"field":"RiskScore"}],
 *  "filter":{"kind":"field","field":"Country","operator":"Eq","value":"NZ"}}
 * }</pre>
 *
 * <ul>
 *   <li>{@code POST /intent}: execute a read intent as the caller
 *   <li>{@code POST /intent/explain}: how it resolves and what the caller's policy leaves; nothing executes
 *   <li>{@code GET /intent/capabilities}: what the caller may read, by entity, field, relationship
 *   <li>{@code POST /intent/mutation}: execute, dry-run, approve or execute-approved a semantic command
 * </ul>
 *
 * <p>The caller (tenant and role) comes from the {@code X-Foundgine-Tenant} and {@code
 * X-Foundgine-Role} headers and never from the body. DEMO ONLY: a real host derives identity from
 * an authenticated principal; see {@link IntentCaller}.
 *
 * <p>MCP: the {@code foundgine_intent} tool takes {@code {"intent": {...}, "mode":
 * "execute|explain|capabilities"}} and uses the same runtime handler, with the caller taken from the same
 * headers of the {@code /mcp} request.
 */
public final class AdvancedIntentEndpoint {
    public static final String PATH = "/intent";
    public static final int MAX_BODY_BYTES = FoundgineOpenIntent.MAX_INTENT_BYTES;

    private final SupplyChainIntentService service;
    private final IFoundgineIntentHandler<IntentCaller> handler;
    private final FoundgineOpenIntent<IntentCaller> openIntent;

    @FunctionalInterface
    public interface MutationDispatcher {
        CompletionStage<FoundgineIntentResult> dispatch(String json, IntentCaller caller, String correlationId);
    }

    private final MutationDispatcher mutationDispatcher;

    public AdvancedIntentEndpoint(SupplyChainIntentService service) {
        this(service, new SupplyChainRuntimeIntentHandler(service), (MutationDispatcher) null);
    }

    public AdvancedIntentEndpoint(
            SupplyChainIntentService service, IFoundgineIntentHandler<IntentCaller> handler) {
        this(service, handler, (MutationDispatcher) null);
    }

    /** Source-compatible adapter for dispatchers that do not consume correlation metadata. */
    public AdvancedIntentEndpoint(
            SupplyChainIntentService service,
            IFoundgineIntentHandler<IntentCaller> handler,
            BiFunction<String, IntentCaller, CompletionStage<FoundgineIntentResult>> mutationDispatcher) {
        this(service, handler, mutationDispatcher == null ? (MutationDispatcher) null
                : (json, caller, correlationId) -> mutationDispatcher.apply(json, caller));
    }

    public AdvancedIntentEndpoint(
            SupplyChainIntentService service,
            IFoundgineIntentHandler<IntentCaller> handler,
            MutationDispatcher mutationDispatcher) {
        this.service = Objects.requireNonNull(service, "service");
        this.handler = Objects.requireNonNull(handler, "handler");
        this.mutationDispatcher = mutationDispatcher;
        this.openIntent = new FoundgineOpenIntent<>(handler, this::parseIntent);
    }

    /** Shared protocol-neutral handler mounted by the HTTP, MCP and GraphQL surfaces. */
    public IFoundgineIntentHandler<IntentCaller> handler() {
        return handler;
    }

    /** The sample's intent language, shared by every surface. */
    public com.foundgine.core.semantic.intent.ReadIntent parseIntent(String json) {
        return service.parseIntent(json);
    }

    public java.util.Set<String> knownTenants() {
        return service.knownTenants();
    }

    /** Mounts the library's {@link FoundgineIntentHttpRoutes}; an unknown tenant or role is refused with 403. */
    public void register(HttpServer server) {
        FoundgineIntentHttpRoutes.MutationDispatcher<IntentCaller> mutations = mutationDispatcher == null ? null
                : (json, caller, correlationId) ->
                        CompletableFuture.completedFuture(invokeMutation(caller, json, correlationId));
        var routes = FoundgineIntentHttpRoutes.map(PATH, openIntent, this::caller, mutations);
        server.createContext(PATH, new GatewayHttpHandlerAdapter(new GatewayHttpRouter(routes, request -> {
            try {
                caller(request);
                return GatewayHttpAuthorizer.Decision.ALLOWED;
            } catch (SecurityException denied) {
                return GatewayHttpAuthorizer.Decision.FORBIDDEN;
            }
        }).withErrorBodies((request, status) -> switch (status) {
            case 403 -> refusal(request);
            case 404 -> "Unknown intent path.";
            default -> null;
        })));
    }

    private String refusal(GatewayHttpRequest request) {
        try {
            caller(request);
            return "The caller is not allowed.";
        } catch (SecurityException denied) {
            return denied.getMessage();
        }
    }

    private IntentCaller caller(GatewayHttpRequest request) {
        return IntentCaller.resolve(
                request.header(IntentCaller.TENANT_HEADER),
                request.header(IntentCaller.ROLE_HEADER),
                request.header(IntentCaller.USER_HEADER),
                service.knownTenants());
    }

    /** The caller for a request, from headers only. */
    public IntentCaller caller(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders();
        return IntentCaller.resolve(
                headers.getFirst(IntentCaller.TENANT_HEADER),
                headers.getFirst(IntentCaller.ROLE_HEADER),
                headers.getFirst(IntentCaller.USER_HEADER),
                service.knownTenants());
    }

    // ------------------------------------------------------------------ MCP

    /**
     * Runs the library's {@code foundgine_intent} MCP tool for this caller. Completes with the JSON text of the result,
     * or fails with an {@link IllegalArgumentException} whose message starts with the failure type.
     */
    public CompletionStage<String> callTool(IntentCaller caller, JsonNode arguments) {
        return callTool(caller, arguments, null);
    }

    public CompletionStage<String> callTool(IntentCaller caller, JsonNode arguments, String correlationId) {
        var tool = FoundgineIntentMcpTools
                .addTo(FoundgineMcpServer.builder(), openIntent, () -> caller, () -> correlationId)
                .build().tools().iterator().next();
        try {
            return tool.handler().call(arguments, CancellationToken.NONE);
        } catch (Exception error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    /** Dispatches a protocol-neutral mutation command through the same runtime handler. */
    public FoundgineIntentResult invokeMutation(IntentCaller caller, String mutationJson) {
        return invokeMutation(caller, mutationJson, null);
    }

    public FoundgineIntentResult invokeMutation(IntentCaller caller, String mutationJson, String correlationId) {
        if (mutationDispatcher == null) {
            return FoundgineIntentResult.failure(FoundgineIntentOutcome.FORBIDDEN,
                    "mutation_not_configured", "Mutations are not configured on this endpoint.");
        }
        try {
            return mutationDispatcher.dispatch(mutationJson, caller, correlationId).toCompletableFuture().join();
        } catch (Throwable error) {
            var failure = SupplyChainIntentService.failure(error);
            var outcome = switch (failure.status()) {
                case 400 -> FoundgineIntentOutcome.INVALID_INTENT;
                case 403 -> FoundgineIntentOutcome.FORBIDDEN;
                case 504 -> FoundgineIntentOutcome.TIMEOUT;
                default -> FoundgineIntentOutcome.FAILED;
            };
            return FoundgineIntentResult.failure(outcome, failure.type(), failure.message());
        }
    }

    /** Applies the library's open-intent rules (mode, size, correlation id, parsing) to one read request. */
    public FoundgineIntentResult invoke(IntentCaller caller, String mode, String intentJson) {
        return invoke(caller, mode, intentJson, null);
    }

    public FoundgineIntentResult invoke(IntentCaller caller, String mode, String intentJson, String correlationId) {
        return openIntent.invoke(caller, mode, intentJson, correlationId);
    }
}
