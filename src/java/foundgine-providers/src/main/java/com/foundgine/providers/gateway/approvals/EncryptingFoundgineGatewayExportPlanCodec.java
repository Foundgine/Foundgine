package com.foundgine.providers.gateway.approvals;

import com.foundgine.runtime.PlanApproval;
import java.util.Objects;

/** AES-256-GCM encryption of export plans around a host codec, with rotatable key ids. */
public final class EncryptingFoundgineGatewayExportPlanCodec implements FoundgineGatewayExportPlanCodec {
    private final FoundgineGatewayExportPlanCodec inner;
    private final FoundgineGatewayApprovalKeyProvider keys;

    public EncryptingFoundgineGatewayExportPlanCodec(
            FoundgineGatewayExportPlanCodec inner, FoundgineGatewayApprovalKeyProvider keys) {
        this.inner = Objects.requireNonNull(inner, "inner");
        this.keys = Objects.requireNonNull(keys, "keys");
    }

    @Override public String encodePlan(PlanApproval plan) {
        String keyId = keys.currentKeyId();
        ApprovalPayloadEnvelope.requireKeyId(keyId);
        return ApprovalPayloadEnvelope.seal(inner.encodePlan(plan), keyId, keys.key(keyId));
    }

    @Override public PlanApproval decodePlan(String payload) {
        return inner.decodePlan(ApprovalPayloadEnvelope.open(payload, keys));
    }
}
