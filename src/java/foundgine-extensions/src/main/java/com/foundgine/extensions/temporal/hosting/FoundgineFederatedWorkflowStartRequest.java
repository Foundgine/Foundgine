package com.foundgine.extensions.temporal.hosting;

import com.foundgine.workflow.IntentComposition;
import java.util.UUID;

/** Invocation supplies a grounded plan, never workflow definitions, operation names or YAML contracts. */
public record FoundgineFederatedWorkflowStartRequest(String tenantId, String initiator, String process,
        String businessKey, String payloadJson, IntentComposition.Plan groundedPlan,
        String correlationId, UUID sourceMessageId) {}
