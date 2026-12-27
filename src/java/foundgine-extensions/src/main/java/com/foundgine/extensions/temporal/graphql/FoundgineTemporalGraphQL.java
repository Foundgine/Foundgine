package com.foundgine.extensions.temporal.graphql;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.semantic.security.execution.ISecurityExecutionContextProvider;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowIntentSubmission;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStartRequest;
import com.foundgine.extensions.temporal.hosting.IFoundgineWorkflowClient;
import com.foundgine.extensions.temporal.hosting.IFoundgineWorkflowStarter;
import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.GraphqlErrorBuilder;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeRuntimeWiring;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Temporal workflows over GraphQL, with the same rules as {@code FoundgineTemporalMcpTools}: tenant and subject come
 * only from the host security context, workflow ids are built from the authenticated tenant, and
 * {@code decideWorkflow} is in the schema only when the host supplies {@code canDecide}.
 *
 * <p>The route is separate from {@code GraphQLHttpHandler}, which serves entity queries and mutations.
 */
public final class FoundgineTemporalGraphQL {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final IFoundgineWorkflowStarter starter;
    private final IFoundgineWorkflowClient client;
    private final ISecurityExecutionContextProvider security;
    private final int maxPayloadBytes;
    private final Predicate<SecurityExecutionContext> canDecide;
    private final FoundgineWorkflowIntentSubmission intents;
    private final GraphQL graphQL;

    private FoundgineTemporalGraphQL(IFoundgineWorkflowStarter starter, IFoundgineWorkflowClient client,
            ISecurityExecutionContextProvider security, int maxPayloadBytes, Predicate<SecurityExecutionContext> canDecide,
            FoundgineWorkflowIntentSubmission intents) {
        this.intents = intents;
        this.starter = Objects.requireNonNull(starter, "starter");
        this.client = Objects.requireNonNull(client, "client");
        this.security = Objects.requireNonNull(security, "security");
        this.maxPayloadBytes = maxPayloadBytes;
        this.canDecide = canDecide;
        this.graphQL = build();
    }

    /**
     * A {@code POST} route that requires authorization.
     *
     * @param path for example {@code /graphql/workflows}
     * @param canDecide null leaves {@code decideWorkflow} out
     */
    public static GatewayHttpRoute route(String path, IFoundgineWorkflowStarter starter, IFoundgineWorkflowClient client,
            ISecurityExecutionContextProvider security, int maxPayloadBytes,
            Predicate<SecurityExecutionContext> canDecide) {
        return route(path, starter, client, security, maxPayloadBytes, canDecide, null);
    }

    /** @param intents non-null adds {@code submitWorkflowIntent} */
    public static GatewayHttpRoute route(String path, IFoundgineWorkflowStarter starter, IFoundgineWorkflowClient client,
            ISecurityExecutionContextProvider security, int maxPayloadBytes,
            Predicate<SecurityExecutionContext> canDecide, FoundgineWorkflowIntentSubmission intents) {
        var api = new FoundgineTemporalGraphQL(starter, client, security, maxPayloadBytes, canDecide, intents);
        return new GatewayHttpRoute("POST", path, true, api::handle);
    }

    private GraphQL build() {
        var sdl = "type Query { workflowStatus(process: String!, businessKey: String!): WorkflowStatus }\n"
                + "type Mutation {\n"
                + "  startWorkflow(process: String!, businessKey: String!, payloadJson: String): WorkflowStart\n"
                + "  cancelWorkflow(process: String!, businessKey: String!): Boolean\n"
                + (canDecide == null ? "" : "  decideWorkflow(process: String!, businessKey: String!, step: String!,"
                        + " approved: Boolean!, reason: String): Boolean\n")
                + (intents == null ? "" : "  submitWorkflowIntent(intent: String!, businessKey: String!,"
                        + " payloadJson: String): WorkflowStart\n")
                + "}\n"
                + "type WorkflowStart { workflowId: String! alreadyExisted: Boolean! }\n"
                + "type WorkflowStatus { workflowId: String! temporalStatus: String! process: WorkflowProcess }\n"
                + "type WorkflowProcess { process: String! state: String! currentStep: String completedSteps: [String!]!\n"
                + "  compensatedSteps: [String!]! pendingApprovalStep: String failure: String }\n";

        var mutations = TypeRuntimeWiring.newTypeWiring("Mutation")
                .dataFetcher("startWorkflow", guarded(this::start))
                .dataFetcher("cancelWorkflow", guarded(this::cancel));
        if (canDecide != null) mutations.dataFetcher("decideWorkflow", guarded(this::decide));
        if (intents != null) mutations.dataFetcher("submitWorkflowIntent", guarded(env -> {
            var result = intents.submit(env.getArgument("intent"), env.getArgument("businessKey"),
                    env.getArgument("payloadJson"));
            return Map.of("workflowId", result.workflowId(), "alreadyExisted", result.alreadyExisted());
        }));
        var wiring = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("workflowStatus", guarded(this::status)))
                .type(mutations)
                .build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring)).build();
    }

    private void handle(GatewayHttpRequest req, GatewayHttpResponse res) throws IOException {
        int limit = maxPayloadBytes + 4096;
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
        res.status(200);
        res.writeJson(JSON.writeValueAsString(graphQL.execute(input.build()).toSpecification()));
    }

    private static void fail(GatewayHttpResponse res, int status, String message) throws IOException {
        res.status(status);
        res.writeJson(JSON.createObjectNode()
                .set("errors", JSON.createArrayNode().add(JSON.createObjectNode().put("message", message)))
                .toString());
    }

    /** Only messages written for the caller leave the server. */
    private static DataFetcher<Object> guarded(DataFetcher<Object> inner) {
        return env -> {
            try {
                return inner.get(env);
            } catch (IllegalArgumentException | SecurityException ex) {
                return error(env, ex.getMessage());
            } catch (Exception ex) {
                return error(env, "The workflow request could not be completed.");
            }
        };
    }

    private static Object error(DataFetchingEnvironment env, String message) {
        return DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(env).message("%s", message).build())
                .build();
    }

    private Object start(DataFetchingEnvironment env) {
        var caller = caller();
        String payload = env.getArgument("payloadJson");
        if (payload == null || payload.isBlank()) payload = "{}";
        if (payload.getBytes(StandardCharsets.UTF_8).length > maxPayloadBytes)
            throw new IllegalArgumentException("Payload too large.");
        try {
            if (JSON.readTree(payload) == null) throw new IllegalArgumentException("The payload must be valid JSON.");
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The payload must be valid JSON.");
        }
        var result = starter.start(new FoundgineWorkflowStartRequest(caller.tenant(), caller.subject(),
                env.getArgument("process"), env.getArgument("businessKey"), payload));
        return Map.of("workflowId", result.workflowId(), "alreadyExisted", result.alreadyExisted());
    }

    private Object status(DataFetchingEnvironment env) {
        var id = workflowId(caller(), env);
        var description = client.describe(id);
        if (description == null) throw new IllegalArgumentException("Workflow not found.");
        var out = new LinkedHashMap<String, Object>();
        out.put("workflowId", id);
        out.put("temporalStatus", description.status().displayName());
        var p = description.process();
        if (p != null) {
            var process = new LinkedHashMap<String, Object>();
            process.put("process", p.process());
            process.put("state", p.state());
            process.put("currentStep", p.currentStep());
            process.put("completedSteps", p.completedSteps());
            process.put("compensatedSteps", p.compensatedSteps());
            process.put("pendingApprovalStep", p.pendingApprovalStep());
            process.put("failure", p.failure());
            out.put("process", process);
        }
        return out;
    }

    private Object cancel(DataFetchingEnvironment env) {
        if (!client.cancel(workflowId(caller(), env))) throw new IllegalArgumentException("Workflow not found.");
        return true;
    }

    private Object decide(DataFetchingEnvironment env) {
        var caller = caller();
        if (!canDecide.test(caller)) throw new SecurityException("The caller is not an eligible approver.");
        String step = env.getArgument("step");
        if (step.isBlank()) throw new IllegalArgumentException("Step is required.");
        boolean approved = env.<Boolean>getArgument("approved");
        // DecidedBy is stamped from the trusted context, never from the request.
        var decision = new FoundgineApprovalDecision(step, approved, env.getArgument("reason"), caller.subject());
        if (!client.signalDecision(workflowId(caller, env), decision))
            throw new IllegalArgumentException("Workflow not found.");
        return true;
    }

    private SecurityExecutionContext caller() {
        var context = security.getSecurityExecutionContext();
        if (context == null || context.tenant() == null || context.tenant().isBlank())
            throw new SecurityException("An authenticated caller with a tenant is required.");
        return context;
    }

    private String workflowId(SecurityExecutionContext caller, DataFetchingEnvironment env) {
        return starter.workflowId(caller.tenant(), env.getArgument("process"), env.getArgument("businessKey"));
    }
}
