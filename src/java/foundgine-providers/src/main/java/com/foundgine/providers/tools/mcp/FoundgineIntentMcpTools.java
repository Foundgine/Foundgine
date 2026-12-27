package com.foundgine.providers.tools.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.providers.tools.intent.FoundgineOpenIntent;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Java counterpart of the C# {@code FoundgineIntentMcpTools}: the {@code foundgine_intent} tool. */
public final class FoundgineIntentMcpTools {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FoundgineIntentMcpTools() {}

    /** @param principal the authenticated caller of the current request, or null when there is none */
    public static <P> FoundgineMcpServer.Builder addTo(
            FoundgineMcpServer.Builder builder, FoundgineOpenIntent<P> intents, Supplier<P> principal) {
        return addTo(builder, intents, principal, () -> null);
    }

    /**
     * @param principal the authenticated caller of the current request, or null when there is none
     * @param correlationId the current request's correlation id from the host, never from tool arguments; one is
     *     generated when it supplies null or blank
     */
    public static <P> FoundgineMcpServer.Builder addTo(FoundgineMcpServer.Builder builder,
            FoundgineOpenIntent<P> intents, Supplier<P> principal, Supplier<String> correlationId) {
        Objects.requireNonNull(builder, "builder");
        Objects.requireNonNull(intents, "intents");
        Objects.requireNonNull(principal, "principal");
        Objects.requireNonNull(correlationId, "correlationId");
        var schema = JSON.createObjectNode().put("type", "object");
        var properties = schema.putObject("properties");
        properties.putObject("intent").put("type", "object");
        properties.putObject("mode").put("type", "string");
        // readOnly: the handler's execute operation takes read intents only.
        return builder.addTool(new FoundgineMcpServer.Tool("foundgine_intent",
                "Submit an open Foundgine semantic intent. Supply a provider-neutral JSON intent and choose execute, explain"
                        + " or capabilities. The authenticated caller is supplied by the host and must never be an argument.",
                schema, true, (arguments, cancellation) -> {
                    cancellation.throwIfCancellationRequested();
                    var intent = arguments.get("intent");
                    var intentJson = intent == null || intent.isNull() ? null
                            : intent.isTextual() ? intent.asText() : intent.toString();
                    var result = intents.invoke(principal.get(), arguments.path("mode").asText("execute"), intentJson,
                            correlationId.get());
                    if (!result.succeeded())
                        throw new IllegalArgumentException(result.errorCode() + ": " + result.errorMessage());
                    try {
                        return CompletableFuture.completedFuture(FoundgineMcpJson.WRITER.writeValueAsString(result.data()));
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("Could not serialize the intent result.", e);
                    }
                }));
    }
}
