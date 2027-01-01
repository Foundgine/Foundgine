package com.foundgine.providers.gateway.approvals;

import com.foundgine.runtime.PlanApproval;

/**
 * Host-supplied, native-image-friendly serialization of an export plan. The plan carries no security context.
 * Encrypt it at rest, for example with {@link EncryptingFoundgineGatewayExportPlanCodec}.
 */
public interface FoundgineGatewayExportPlanCodec {
    String encodePlan(PlanApproval plan);

    PlanApproval decodePlan(String payload);
}
