package com.foundgine.extensions.temporal.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.foundgine.core.semantic.security.execution.ISecurityExecutionContextProvider;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowIntentSubmission;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowStartRequest;
import com.foundgine.extensions.temporal.hosting.IFoundgineWorkflowClient;
import com.foundgine.extensions.temporal.hosting.IFoundgineWorkflowStarter;
import com.foundgine.providers.tools.mcp.FoundgineMcpServer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Exposes Temporal workflows as MCP tools, with the same rules as {@code FoundgineTemporalRoutes}: tenant and subject
 * come only from the host security context, and workflow ids are built from the authenticated tenant.
 *
 * <p>The decision tool is registered only when the host supplies {@code canDecide}, because a model can call any tool
 * it is offered. The workflow still refuses the initiator as approver unless the step allows it.
 */
public final class FoundgineTemporalMcpTools {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final IFoundgineWorkflowStarter starter;
    private final IFoundgineWorkflowClient client;
    private final ISecurityExecutionContextProvider security;
    private final int maxPayloadBytes;

    private FoundgineTemporalMcpTools(IFoundgineWorkflowStarter starter, IFoundgineWorkflowClient client,
            ISecurityExecutionContextProvider security, int maxPayloadBytes) {
        this.starter = Objects.requireNonNull(starter, "starter");
        this.client = Objects.requireNonNull(client, "client");
        this.security = Objects.requireNonNull(security, "security");
        this.maxPayloadBytes = maxPayloadBytes;
    }

    /** @param canDecide null leaves the decision tool out */
    public static FoundgineMcpServer.Builder addTo(FoundgineMcpServer.Builder builder, IFoundgineWorkflowStarter starter,
            IFoundgineWorkflowClient client, ISecurityExecutionContextProvider security, int maxPayloadBytes,
            Predicate<SecurityExecutionContext> canDecide) {
        var t = new FoundgineTemporalMcpTools(starter, client, security, maxPayloadBytes);
        add(builder, "foundgine_workflow_start", "Start a workflow process. Starting the same business key again is safe.",
                false, withPayload(schema("process", "businessKey")), t::start);
        add(builder, "foundgine_workflow_status", "Read the status of a workflow.", true,
                schema("process", "businessKey"), t::status);
        add(builder, "foundgine_workflow_cancel", "Request cancellation of a workflow.", false,
                schema("process", "businessKey"), t::cancel);
        if (canDecide != null) {
            var schema = schema("process", "businessKey", "step");
            ((ObjectNode) schema.get("properties")).putObject("approved").put("type", "boolean");
            ((ObjectNode) schema.get("properties")).putObject("reason").put("type", "string");
            schema.withArray("required").add("approved");
            add(builder, "foundgine_workflow_decide", "Approve or reject a workflow step as the authenticated caller.",
                    false, schema, args -> t.decide(args, canDecide));
        }
        return builder;
    }

    /** Adds {@code foundgine_workflow_intent}. Offer it only when the host has a planner. */
    public static FoundgineMcpServer.Builder addIntentTo(
            FoundgineMcpServer.Builder builder, FoundgineWorkflowIntentSubmission submission) {
        var schema = schema("intent", "businessKey");
        withPayload(schema);
        add(builder, "foundgine_workflow_intent", "Start a workflow from an open intent. The host grounds it into a plan.",
                false, schema, args -> {
                    var result = submission.submit(text(args, "intent"), text(args, "businessKey"),
                            args.has("payload") ? args.get("payload").toString() : null);
                    return JSON.createObjectNode().put("workflowId", result.workflowId())
                            .put("alreadyExisted", result.alreadyExisted());
                });
        return builder;
    }

    private interface Call { Object run(JsonNode arguments); }

    private static void add(FoundgineMcpServer.Builder builder, String name, String description, boolean readOnly,
            ObjectNode schema, Call call) {
        builder.addTool(new FoundgineMcpServer.Tool(name, description, schema, readOnly, (args, ct) -> {
            ct.throwIfCancellationRequested();
            return CompletableFuture.completedFuture(write(call.run(args)));
        }));
    }

    private Object start(JsonNode args) {
        var caller = caller();
        var payload = args.path("payload").isMissingNode() ? "{}" : args.get("payload").toString();
        if (payload.getBytes(StandardCharsets.UTF_8).length > maxPayloadBytes)
            throw new IllegalArgumentException("Payload too large.");
        var result = starter.start(new FoundgineWorkflowStartRequest(caller.tenant(), caller.subject(),
                text(args, "process"), text(args, "businessKey"), payload));
        return JSON.createObjectNode().put("workflowId", result.workflowId())
                .put("alreadyExisted", result.alreadyExisted());
    }

    private Object status(JsonNode args) {
        var id = workflowId(caller(), args);
        var description = client.describe(id);
        if (description == null) throw new IllegalArgumentException("Workflow not found.");
        var out = JSON.createObjectNode().put("workflowId", id)
                .put("temporalStatus", description.status().displayName());
        out.set("process", JSON.valueToTree(description.process()));
        return out;
    }

    private Object cancel(JsonNode args) {
        if (!client.cancel(workflowId(caller(), args))) throw new IllegalArgumentException("Workflow not found.");
        return JSON.createObjectNode().put("accepted", true);
    }

    private Object decide(JsonNode args, Predicate<SecurityExecutionContext> canDecide) {
        var caller = caller();
        if (!canDecide.test(caller)) throw new SecurityException("The caller is not an eligible approver.");
        var approved = args.get("approved");
        if (approved == null || !approved.isBoolean()) throw new IllegalArgumentException("'approved' must be a boolean.");
        var decision = new FoundgineApprovalDecision(text(args, "step"), approved.booleanValue(),
                args.path("reason").isTextual() ? args.get("reason").asText() : null, caller.subject());
        if (!client.signalDecision(workflowId(caller, args), decision))
            throw new IllegalArgumentException("Workflow not found.");
        return JSON.createObjectNode().put("accepted", true);
    }

    private SecurityExecutionContext caller() {
        var context = security.getSecurityExecutionContext();
        if (context == null || context.tenant() == null || context.tenant().isBlank())
            throw new SecurityException("An authenticated caller with a tenant is required.");
        return context;
    }

    private String workflowId(SecurityExecutionContext caller, JsonNode args) {
        return starter.workflowId(caller.tenant(), text(args, "process"), text(args, "businessKey"));
    }

    private static String text(JsonNode args, String name) {
        var value = args == null ? null : args.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank())
            throw new IllegalArgumentException("'" + name + "' must be a non-empty string.");
        return value.asText();
    }

    private static ObjectNode schema(String... required) {
        var schema = JSON.createObjectNode().put("type", "object");
        var properties = schema.putObject("properties");
        var names = schema.putArray("required");
        for (var name : required) {
            properties.putObject(name).put("type", "string");
            names.add(name);
        }
        return schema;
    }

    private static ObjectNode withPayload(ObjectNode schema) {
        ((ObjectNode) schema.get("properties")).putObject("payload").put("type", "object");
        return schema;
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize the workflow response.", e);
        }
    }
}
