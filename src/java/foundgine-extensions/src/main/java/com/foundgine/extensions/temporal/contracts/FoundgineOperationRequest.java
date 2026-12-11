package com.foundgine.extensions.temporal.contracts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record FoundgineOperationRequest(String operation, String tenantId, String initiator, String correlationId,
        String payloadJson, Map<String, String> outputs, boolean compensation, String integration,
        FoundgineGroundedStepContext grounding, FoundgineFederatedWorkflowContext federation) {
    public FoundgineOperationRequest(String operation, String tenantId, String initiator, String correlationId,
            String payloadJson, Map<String, String> outputs, boolean compensation) {
        this(operation, tenantId, initiator, correlationId, payloadJson, outputs, compensation, null, null, null);
    }
    public FoundgineOperationRequest(String operation, String tenantId, String initiator, String correlationId,
            String payloadJson, Map<String, String> outputs, boolean compensation, String integration) {
        this(operation, tenantId, initiator, correlationId, payloadJson, outputs, compensation, integration, null, null);
    }
    public FoundgineOperationRequest {
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs == null ? Map.of() : outputs));
    }
}
