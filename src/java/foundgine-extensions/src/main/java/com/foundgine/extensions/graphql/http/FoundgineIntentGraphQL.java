package com.foundgine.extensions.graphql.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import com.foundgine.providers.tools.intent.FoundgineIntentHttpRoutes.MutationDispatcher;
import com.foundgine.providers.tools.intent.FoundgineOpenIntent;
import com.foundgine.runtime.FoundgineIntentResult;
import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.schema.DataFetchingEnvironment;
import graphql.GraphqlErrorBuilder;
import graphql.execution.CoercedVariables;
import graphql.execution.DataFetcherResult;
import graphql.language.ArrayValue;
import graphql.language.BooleanValue;
import graphql.language.EnumValue;
import graphql.language.FloatValue;
import graphql.language.IntValue;
import graphql.language.ObjectValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.Coercing;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeRuntimeWiring;
import com.foundgine.runtime.FoundgineIntentOutcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Java counterpart of the C# {@code FoundgineIntentGraphQLResolver}: {@code foundgineIntent(intent: Any, mode: String):
 * Any}. Pass an object intent in variables, or a JSON string. When the host supplies a mutation dispatcher the schema
 * also has {@code foundgineMutation(mutation: Any!): Any}; C# exposes the same field through
 * {@code FoundgineIntentMutationGraphQLResolver}.
 */
public final class FoundgineIntentGraphQL {
    // Dates are ISO-8601 strings, as in C#.
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private FoundgineIntentGraphQL() {}

    /** A {@code POST} route that requires authorization. */
    public static <P> GatewayHttpRoute route(
            String path, FoundgineOpenIntent<P> intents, Function<GatewayHttpRequest, P> principal) {
        return route(path, intents, principal, null);
    }

    /** @param mutations the application's mutation boundary, or null to leave the schema read-only */
    public static <P> GatewayHttpRoute route(String path, FoundgineOpenIntent<P> intents,
            Function<GatewayHttpRequest, P> principal, MutationDispatcher<P> mutations) {
        Objects.requireNonNull(intents, "intents");
        Objects.requireNonNull(principal, "principal");
        return new GatewayHttpRoute("POST", path, true, (req, res) -> handle(req, res, intents, principal, mutations));
    }

    private static <P> void handle(GatewayHttpRequest req, GatewayHttpResponse res, FoundgineOpenIntent<P> intents,
            Function<GatewayHttpRequest, P> principal, MutationDispatcher<P> mutations) throws IOException {
        int limit = FoundgineOpenIntent.MAX_INTENT_BYTES + 4096;
        var bytes = req.body().readNBytes(limit + 1);
        if (bytes.length > limit) { fail(res, 413, "Payload too large."); return; }
        JsonNode body;
        try {
            body = JSON.readTree(bytes);
        } catch (IOException invalid) {
            fail(res, 400, "Request body must be a JSON object.");
            return;
        }
        if (body == null || !body.path("query").isTextual()) { fail(res, 400, "A GraphQL query is required."); return; }

        var input = ExecutionInput.newExecutionInput().query(body.get("query").asText());
        if (body.path("operationName").isTextual()) input.operationName(body.get("operationName").asText());
        if (body.path("variables").isObject()) {
            var variables = new LinkedHashMap<String, Object>();
            body.get("variables").fields()
                    .forEachRemaining(e -> variables.put(e.getKey(), JSON.convertValue(e.getValue(), Object.class)));
            input.variables(variables);
        }
        var graphQL = build(intents, principal.apply(req), req.header("X-Correlation-Id"), mutations);
        res.status(200);
        res.writeJson(JSON.writeValueAsString(graphQL.execute(input.build()).toSpecification()));
    }

    private static <P> GraphQL build(
            FoundgineOpenIntent<P> intents, P caller, String correlationId, MutationDispatcher<P> mutations) {
        DataFetcher<Object> resolver = env -> {
            Object intent = env.getArgument("intent");
            var intentJson = intent == null ? null : intent instanceof String s ? s : JSON.writeValueAsString(intent);
            return answer(env, intents.invoke(caller, env.getArgument("mode"), intentJson, correlationId));
        };
        var sdl = "scalar Any\ntype Query { foundgineIntent(intent: Any, mode: String = \"execute\"): Any }";
        var builder = RuntimeWiring.newRuntimeWiring()
                .scalar(anyScalar())
                .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("foundgineIntent", resolver));
        if (mutations != null) {
            sdl += "\ntype Mutation { foundgineMutation(mutation: Any!): Any }";
            DataFetcher<Object> mutate = env -> {
                Object mutation = env.getArgument("mutation");
                var json = mutation instanceof String s ? s : JSON.writeValueAsString(mutation);
                return answer(env, mutate(mutations, json, caller, correlationId));
            };
            builder.type(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("foundgineMutation", mutate));
        }
        var wiring = builder.build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring)).build();
    }

    private static Object answer(DataFetchingEnvironment env, FoundgineIntentResult result) {
        if (result.succeeded()) return JSON.convertValue(result.data(), Object.class);
        return DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(env).message("%s", result.errorMessage())
                        .extensions(Map.of("code", result.errorCode())).build())
                .build();
    }

    /** The caller, correlation id and size rules of the HTTP mutation route. */
    private static <P> FoundgineIntentResult mutate(
            MutationDispatcher<P> mutations, String json, P caller, String supplied) {
        if (caller == null)
            return FoundgineIntentResult.failure(FoundgineIntentOutcome.UNAUTHENTICATED, "unauthenticated",
                    "An authenticated caller is required.");
        var id = supplied == null || supplied.isBlank() ? UUID.randomUUID().toString() : supplied;
        if (!id.matches("[A-Za-z0-9._:-]{1,128}"))
            return FoundgineIntentResult.failure(FoundgineIntentOutcome.INVALID_INTENT, "invalid_intent",
                    "The correlation id must be 1-128 safe characters.");
        if (json.getBytes(StandardCharsets.UTF_8).length > FoundgineOpenIntent.MAX_INTENT_BYTES)
            return FoundgineIntentResult.failure(FoundgineIntentOutcome.INVALID_INTENT, "invalid_intent",
                    "A mutation may not exceed " + FoundgineOpenIntent.MAX_INTENT_BYTES + " bytes.");
        try {
            return mutations.dispatch(json, caller, id).toCompletableFuture().join();
        } catch (RuntimeException ex) {
            return FoundgineIntentResult.failure(FoundgineIntentOutcome.FAILED, "internal_error",
                    "The mutation could not be completed.");
        }
    }

    private static GraphQLScalarType anyScalar() {
        return GraphQLScalarType.newScalar().name("Any").coercing(new Coercing<Object, Object>() {
            @Override public Object serialize(Object value, GraphQLContext context, Locale locale) { return value; }
            @Override public Object parseValue(Object value, GraphQLContext context, Locale locale) { return value; }
            @Override public Object parseLiteral(Value<?> value, CoercedVariables variables, GraphQLContext context, Locale locale) {
                // Inline objects and lists are accepted, as by HotChocolate's AnyType in C#.
                return literal(value, variables);
            }
        }).build();
    }

    private static Object literal(Value<?> value, CoercedVariables variables) {
        if (value instanceof StringValue s) return s.getValue();
        if (value instanceof IntValue i) return i.getValue();
        if (value instanceof FloatValue f) return f.getValue();
        if (value instanceof BooleanValue b) return b.isValue();
        if (value instanceof EnumValue e) return e.getName();
        if (value instanceof VariableReference v) return variables.get(v.getName());
        if (value instanceof ArrayValue a) {
            var list = new ArrayList<>();
            for (var item : a.getValues()) list.add(literal(item, variables));
            return list;
        }
        if (value instanceof ObjectValue o) {
            var map = new LinkedHashMap<String, Object>();
            for (var field : o.getObjectFields()) map.put(field.getName(), literal(field.getValue(), variables));
            return map;
        }
        return null;
    }

    private static void fail(GatewayHttpResponse res, int status, String message) throws IOException {
        res.status(status);
        res.writeJson(JSON.writeValueAsString(Map.of("errors", java.util.List.of(Map.of("message", message)))));
    }
}
