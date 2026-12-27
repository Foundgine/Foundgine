package com.foundgine.extensions.temporal.hosting;

import com.foundgine.core.semantic.security.execution.ISecurityExecutionContextProvider;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** The open workflow intent shared by the HTTP, MCP and GraphQL adapters. */
public final class FoundgineWorkflowIntentSubmission {
    public static final int MAX_INTENT_BYTES = 65_536;

    private final IFoundgineWorkflowStarter starter;
    private final IFoundgineWorkflowIntentPlanner planner;
    private final ISecurityExecutionContextProvider security;
    private final int maxPayloadBytes;

    public FoundgineWorkflowIntentSubmission(IFoundgineWorkflowStarter starter, IFoundgineWorkflowIntentPlanner planner,
            ISecurityExecutionContextProvider security, int maxPayloadBytes) {
        this.starter = Objects.requireNonNull(starter, "starter");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.security = Objects.requireNonNull(security, "security");
        this.maxPayloadBytes = maxPayloadBytes;
    }

    public int maxPayloadBytes() { return maxPayloadBytes; }

    /** Refusals are {@link IllegalArgumentException} or {@link SecurityException} with a caller-safe message. */
    public FoundgineWorkflowStartResult submit(String intent, String businessKey, String payloadJson) {
        var caller = security.getSecurityExecutionContext();
        if (caller == null || caller.tenant() == null || caller.tenant().isBlank())
            throw new SecurityException("An authenticated caller with a tenant is required.");
        if (intent == null || intent.isBlank() || intent.getBytes(StandardCharsets.UTF_8).length > MAX_INTENT_BYTES)
            throw new IllegalArgumentException("An intent of at most " + MAX_INTENT_BYTES + " bytes is required.");
        var payload = payloadJson == null || payloadJson.isBlank() ? "{}" : payloadJson;
        if (payload.getBytes(StandardCharsets.UTF_8).length > maxPayloadBytes)
            throw new IllegalArgumentException("Payload too large.");
        var planned = planner.plan(intent, caller)
                .orElseThrow(() -> new IllegalArgumentException("The intent could not be planned."));
        return starter.startFederated(new FoundgineFederatedWorkflowStartRequest(caller.tenant(), caller.subject(),
                planned.process(), businessKey, payload, planned.plan(), null, null));
    }
}
