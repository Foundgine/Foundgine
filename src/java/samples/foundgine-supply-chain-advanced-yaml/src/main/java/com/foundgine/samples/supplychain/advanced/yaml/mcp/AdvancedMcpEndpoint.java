package com.foundgine.samples.supplychain.advanced.yaml.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.foundgine.samples.supplychain.advanced.yaml.ambiguity.AmbiguityConnectionStrings;
import com.foundgine.samples.supplychain.advanced.yaml.ambiguity.TopSupplierOverdueOrdersService;
import com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainIntentService;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMcpFacade;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Owns the JSON-RPC MCP HTTP endpoint and its tool dispatch/response handling. */
public final class AdvancedMcpEndpoint {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AdvancedMcpFacade facade;
    private final AdvancedIntentEndpoint intentEndpoint;

    public AdvancedMcpEndpoint(AdvancedMcpFacade facade, AdvancedIntentEndpoint intentEndpoint) {
        this.facade = Objects.requireNonNull(facade, "facade");
        this.intentEndpoint = Objects.requireNonNull(intentEndpoint, "intentEndpoint");
    }

    public void handleMcp(HttpExchange exchange) {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 405, "{\"error\":\"MCP endpoint only accepts POST\"}");
                return;
            }

            JsonNode request = mapper.readTree(exchange.getRequestBody());
            Object id =
                    request.has("id") ? mapper.treeToValue(request.get("id"), Object.class) : null;
            String method = request.path("method").asText("");

            if (!"tools/call".equals(method)) {
                respondRpcError(exchange, id, -32601, "Unsupported MCP method: " + method);
                return;
            }

            JsonNode params = request.path("params");
            String toolName = params.path("name").asText("");
            JsonNode arguments = params.path("arguments");

            CompletionStage<String> resultJson =
                    switch (toolName) {
                        case "foundgine_query" ->
                                facade.queryTools()
                                        .foundgineQuery(arguments.path("intentJson").asText("{}"));
                        case "foundgine_mutation" ->
                                facade.mutate(
                                                arguments.path("mutationJson").asText("{}"),
                                                intentEndpoint.caller(exchange), correlationId(exchange))
                                        .thenApply(this::toJson);
                        case "foundgine_intent" -> callIntentTool(exchange, arguments);
                        case "find_top_supplier_overdue_orders" ->
                                findTopSupplierOverdueOrders(arguments);
                        default -> null;
                    };

            if (resultJson == null) {
                respondRpcToolError(exchange, id, "Unknown MCP tool: " + toolName);
                return;
            }

            resultJson
                    .whenComplete(
                            (json, error) -> {
                                try {
                                    if (error != null) {
                                        respondRpcToolError(exchange, id, toolErrorMessage(toolName, error));
                                    } else {
                                        respondRpcToolSuccess(exchange, id, json);
                                    }
                                } catch (IOException io) {
                                    exchange.close();
                                }
                            })
                    .toCompletableFuture()
                    .join();
        } catch (Exception e) {
            try {
                respondRpcError(exchange, null, -32603, rootMessage(e));
            } catch (IOException io) {
                exchange.close();
            }
        }
    }

    /**
     * The intent tool. Its caller comes from the /mcp request headers, never from tool arguments,
     * so an unknown tenant or role fails the tool call (as "forbidden") rather than the transport.
     */
    private CompletionStage<String> callIntentTool(HttpExchange exchange, JsonNode arguments) {
        try {
            return intentEndpoint.callTool(intentEndpoint.caller(exchange), arguments, correlationId(exchange));
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    /** Intent errors keep their classification (e.g. "forbidden: ..."); other tools keep the root message. */
    private static String toolErrorMessage(String toolName, Throwable error) {
        if ("foundgine_intent".equals(toolName)) {
            // The library tool already reports "type: message"; a refused caller never reaches it.
            var failure = SupplyChainIntentService.failure(error);
            return failure.status() == 403 ? failure.type() + ": " + failure.message() : rootMessage(error);
        }
        return rootMessage(error);
    }

    private static String correlationId(HttpExchange exchange) {
        String supplied = exchange.getRequestHeaders().getFirst("X-Correlation-ID");
        if (supplied == null || supplied.isBlank()) return java.util.UUID.randomUUID().toString();
        if (!supplied.matches("[A-Za-z0-9._:-]{1,128}"))
            throw new IllegalArgumentException("X-Correlation-ID must contain 1-128 safe identifier characters.");
        return supplied;
    }

    // The ambiguity-resolution demo capability from the Foundgine walkthrough
    // (docs-site/walkthrough/index.html): "top supplier in <state>" is not a
    // database key, so it is resolved through ranked candidates + evidence
    // rather than guessed. Unlike foundgine_query/foundgine_mutation above,
    // this is a hand-registered tool that talks directly to Postgres via
    // TopSupplierOverdueOrdersService, exactly as the C# database-backed benchmark MCP host
    // sample registers it outside the generic Foundgine dispatch. Requires
    // FOUNDGINE_POSTGRES_CONNECTION_STRING (see AmbiguityConnectionStrings);
    // if it's unset, only this one tool fails — the rest of the server
    // (which runs against in-memory SupplyChainData) is unaffected.
    private CompletionStage<String> findTopSupplierOverdueOrders(JsonNode arguments) {
        String jdbcUrl = AmbiguityConnectionStrings.jdbcUrl("FOUNDGINE_POSTGRES_CONNECTION_STRING");
        if (jdbcUrl == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException(
                            "FOUNDGINE_POSTGRES_CONNECTION_STRING is required for"
                                    + " find_top_supplier_overdue_orders."));
        }

        String actor = arguments.path("actor").asText("");
        String state = arguments.path("state").asText("");
        String supplierName =
                arguments.hasNonNull("supplierName")
                        ? arguments.path("supplierName").asText()
                        : null;

        try (var connection = DriverManager.getConnection(jdbcUrl)) {
            var service = new TopSupplierOverdueOrdersService(connection);
            var result = service.findTopSupplierOverdueOrders(actor, state, supplierName);
            return CompletableFuture.completedFuture(toJson(result));
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to serialize MCP tool result", e);
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable cursor = t;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor.getMessage() != null ? cursor.getMessage() : cursor.toString();
    }

    private void respondRpcToolSuccess(HttpExchange exchange, Object id, String textPayload)
            throws IOException {
        ObjectNode envelope = mapper.createObjectNode();
        envelope.put("jsonrpc", "2.0");
        envelope.set("id", mapper.valueToTree(id));
        ObjectNode result = envelope.putObject("result");
        result.put("isError", false);
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", textPayload);
        respond(exchange, 200, mapper.writeValueAsString(envelope));
    }

    private void respondRpcToolError(HttpExchange exchange, Object id, String message)
            throws IOException {
        ObjectNode envelope = mapper.createObjectNode();
        envelope.put("jsonrpc", "2.0");
        envelope.set("id", mapper.valueToTree(id));
        ObjectNode result = envelope.putObject("result");
        result.put("isError", true);
        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", message);
        respond(exchange, 200, mapper.writeValueAsString(envelope));
    }

    private void respondRpcError(HttpExchange exchange, Object id, int code, String message)
            throws IOException {
        ObjectNode envelope = mapper.createObjectNode();
        envelope.put("jsonrpc", "2.0");
        envelope.set("id", mapper.valueToTree(id));
        ObjectNode error = envelope.putObject("error");
        error.put("code", code);
        error.put("message", message);
        respond(exchange, 200, mapper.writeValueAsString(envelope));
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

}
