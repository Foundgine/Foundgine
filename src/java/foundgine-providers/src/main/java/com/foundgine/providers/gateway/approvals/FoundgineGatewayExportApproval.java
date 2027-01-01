package com.foundgine.providers.gateway.approvals;

import com.foundgine.runtime.PlanApproval;
import java.time.Instant;

/** Server-side state of one export request. It never holds the requester's warrant. */
public record FoundgineGatewayExportApproval(String handleDigest, String exportId, PlanApproval plan,
        String requestedBy, String tenant, Instant expiresAt, FoundgineGatewayExportState state,
        String approvedBy, Instant approvedAt, long version) {
    FoundgineGatewayExportApproval next(FoundgineGatewayExportState nextState) {
        return new FoundgineGatewayExportApproval(handleDigest, exportId, plan, requestedBy, tenant, expiresAt,
                nextState, approvedBy, approvedAt, version + 1);
    }

    FoundgineGatewayExportApproval approved(String approver, Instant at) {
        return new FoundgineGatewayExportApproval(handleDigest, exportId, plan, requestedBy, tenant, expiresAt,
                FoundgineGatewayExportState.APPROVED, approver, at, version + 1);
    }
}
