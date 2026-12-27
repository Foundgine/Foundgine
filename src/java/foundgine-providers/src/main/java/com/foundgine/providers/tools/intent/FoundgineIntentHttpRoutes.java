package com.foundgine.providers.tools.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.foundgine.providers.gateway.http.GatewayHttpHandler;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import com.foundgine.runtime.FoundgineIntentResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Java counterpart of {@code MapFoundgineIntentEndpoints}: {@code POST {path}}, {@code POST {path}/explain},
 * {@code GET {path}/capabilities} and {@code POST {path}/mutation}. All require authorization. Use a prefix such as
 * {@code /foundgine/intent} to serve them beside the gateway routes.
 */
public final class FoundgineIntentHttpRoutes {
    // Dates are ISO-8601 strings, as in C#.
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    /** The application's mutation boundary. */
    @FunctionalInterface
    public interface MutationDispatcher<P> {
        CompletionStage<FoundgineIntentResult> dispatch(String json, P caller, String correlationId);
    }

    private FoundgineIntentHttpRoutes() {}

    /** @param mutations null makes the mutation route answer 404 {@code mutation_not_configured} */
    public static <P> List<GatewayHttpRoute> map(String path, FoundgineOpenIntent<P> intents,
            Function<GatewayHttpRequest, P> principal, MutationDispatcher<P> mutations) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(intents, "intents");
        Objects.requireNonNull(principal, "principal");
        return List.of(
                new GatewayHttpRoute("POST", path, true, handler(intents, principal, "execute")),
                new GatewayHttpRoute("POST", path + "/explain", true, handler(intents, principal, "explain")),
                new GatewayHttpRoute("GET", path + "/capabilities", true, handler(intents, principal, "capabilities")),
                new GatewayHttpRoute("POST", path + "/mutation", true, (req, res) -> mutate(req, res, principal, mutations)));
    }

    private static <P> GatewayHttpHandler handler(
            FoundgineOpenIntent<P> intents, Function<GatewayHttpRequest, P> principal, String mode) {
        return (req, res) -> {
            String body = null;
            if (!mode.equals("capabilities")) {
                body = read(req, res);
                if (body == null) return;
            }
            respond(res, intents.invoke(principal.apply(req), mode, body, req.header("X-Correlation-Id")));
        };
    }

    private static <P> void mutate(GatewayHttpRequest req, GatewayHttpResponse res,
            Function<GatewayHttpRequest, P> principal, MutationDispatcher<P> mutations) throws IOException {
        if (mutations == null) { error(res, 404, "mutation_not_configured", "Mutations are not configured on this endpoint."); return; }
        var caller = principal.apply(req);
        if (caller == null) { error(res, 401, "unauthenticated", "An authenticated caller is required."); return; }
        var supplied = req.header("X-Correlation-Id");
        var id = supplied == null || supplied.isBlank() ? java.util.UUID.randomUUID().toString() : supplied;
        if (!id.matches("[A-Za-z0-9._:-]{1,128}")) {
            error(res, 400, "invalid_intent", "The correlation id must be 1-128 safe characters.");
            return;
        }
        var body = read(req, res);
        if (body == null) return;
        FoundgineIntentResult result;
        try {
            result = mutations.dispatch(body, caller, id).toCompletableFuture().join();
        } catch (RuntimeException ex) {
            error(res, 500, "internal_error", "The mutation could not be completed.");
            return;
        }
        respond(res, result);
    }

    private static String read(GatewayHttpRequest req, GatewayHttpResponse res) throws IOException {
        var bytes = req.body().readNBytes(FoundgineOpenIntent.MAX_INTENT_BYTES + 1);
        if (bytes.length > FoundgineOpenIntent.MAX_INTENT_BYTES) {
            error(res, 413, "payload_too_large", "An intent may not exceed " + FoundgineOpenIntent.MAX_INTENT_BYTES + " bytes.");
            return null;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void respond(GatewayHttpResponse res, FoundgineIntentResult result) throws IOException {
        if (result.succeeded()) {
            res.status(200);
            res.writeJson(JSON.writeValueAsString(result.data()));
            return;
        }
        int status = switch (result.outcome()) {
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
            case INVALID_INTENT -> 400;
            case TIMEOUT -> 504;
            default -> 500;
        };
        error(res, status, result.errorCode(), result.errorMessage());
    }

    private static void error(GatewayHttpResponse res, int status, String type, String message) throws IOException {
        res.status(status);
        res.writeJson(JSON.writeValueAsString(Map.of("error", Map.of("type", type, "message", message))));
    }
}
