package com.foundgine.extensions.temporal.activities;

import com.foundgine.extensions.temporal.contracts.FoundgineFederatedWorkflowContext;
import com.foundgine.extensions.temporal.contracts.FoundgineGroundedStepContext;
import java.util.Map;

/** Activity context carries trusted plan provenance to the Foundgine authorization boundary. */
public record FoundgineOperationContext(String tenantId, String initiator, String correlationId, String payloadJson,
        Map<String, String> outputs, String idempotencyKey, boolean compensation, int attempt, String integration,
        FoundgineGroundedStepContext grounding, FoundgineFederatedWorkflowContext federation) {
    public FoundgineOperationContext(String tenantId, String initiator, String correlationId, String payloadJson,
            Map<String, String> outputs, String idempotencyKey, boolean compensation, int attempt) {
        this(tenantId, initiator, correlationId, payloadJson, outputs, idempotencyKey, compensation, attempt, null, null, null);
    }
    public FoundgineOperationContext(String tenantId, String initiator, String correlationId, String payloadJson,
            Map<String, String> outputs, String idempotencyKey, boolean compensation, int attempt, String integration) {
        this(tenantId, initiator, correlationId, payloadJson, outputs, idempotencyKey, compensation, attempt, integration, null, null);
    }
}
