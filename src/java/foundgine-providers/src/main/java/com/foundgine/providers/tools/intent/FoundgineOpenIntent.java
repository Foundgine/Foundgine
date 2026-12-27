package com.foundgine.providers.tools.intent;

import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.runtime.FoundgineIntentOutcome;
import com.foundgine.runtime.FoundgineIntentRequest;
import com.foundgine.runtime.FoundgineIntentResult;
import com.foundgine.runtime.IFoundgineIntentHandler;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * The open-intent rules shared by the HTTP, MCP and GraphQL adapters: a mode of {@code execute}, {@code explain} or
 * {@code capabilities} and a provider-neutral JSON intent, handled by the application's {@link IFoundgineIntentHandler}.
 * The caller always comes from the host, never from the request.
 *
 * @param <P> the host's principal type
 */
public final class FoundgineOpenIntent<P> {
    public static final int MAX_INTENT_BYTES = 65_536;

    private final IFoundgineIntentHandler<P> handler;
    private final Function<String, ReadIntent> parser;

    /** @param parser turns intent JSON into a read intent and throws {@link IllegalArgumentException} when it cannot */
    public FoundgineOpenIntent(IFoundgineIntentHandler<P> handler, Function<String, ReadIntent> parser) {
        this.handler = Objects.requireNonNull(handler, "handler");
        this.parser = Objects.requireNonNull(parser, "parser");
    }

    public FoundgineIntentResult invoke(P caller, String mode, String intentJson, String correlationId) {
        if (caller == null)
            return failure(FoundgineIntentOutcome.UNAUTHENTICATED, "unauthenticated", "An authenticated caller is required.");
        var operation = mode == null || mode.isBlank() ? "execute" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!operation.equals("execute") && !operation.equals("explain") && !operation.equals("capabilities"))
            return invalid("Mode must be execute, explain or capabilities.");

        var id = correlationId == null || correlationId.isBlank() ? UUID.randomUUID().toString() : correlationId;
        if (!id.matches("[A-Za-z0-9._:-]{1,128}")) return invalid("The correlation id must be 1-128 safe characters.");

        FoundgineIntentRequest request;
        if (operation.equals("capabilities")) {
            request = FoundgineIntentRequest.capabilities();
        } else {
            if (intentJson == null || intentJson.isBlank()) return invalid("Missing 'intent'.");
            if (intentJson.getBytes(StandardCharsets.UTF_8).length > MAX_INTENT_BYTES)
                return invalid("An intent may not exceed " + MAX_INTENT_BYTES + " bytes.");
            ReadIntent intent;
            try {
                intent = parser.apply(intentJson);
            } catch (IllegalArgumentException ex) {
                return invalid("The intent is not valid.");
            }
            request = operation.equals("explain")
                    ? FoundgineIntentRequest.explain(intent)
                    : FoundgineIntentRequest.execute(intent, id);
        }

        try {
            return handler.handleAsync(request, caller).toCompletableFuture().join();
        } catch (RuntimeException ex) {
            // The handler classifies its own failures; anything that escapes is never described to the caller.
            return failure(FoundgineIntentOutcome.FAILED, "internal_error", "The intent could not be completed.");
        }
    }

    private static FoundgineIntentResult invalid(String message) {
        return failure(FoundgineIntentOutcome.INVALID_INTENT, "invalid_intent", message);
    }

    private static FoundgineIntentResult failure(FoundgineIntentOutcome outcome, String code, String message) {
        return FoundgineIntentResult.failure(outcome, code, message);
    }
}
