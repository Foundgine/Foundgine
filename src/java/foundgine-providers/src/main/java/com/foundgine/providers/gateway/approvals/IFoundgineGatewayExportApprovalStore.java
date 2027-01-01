package com.foundgine.providers.gateway.approvals;

import java.util.Optional;

/** Export approval storage. A state change and its evidence must commit in one transaction; evidence is append-only. */
public interface IFoundgineGatewayExportApprovalStore {
    void create(FoundgineGatewayExportApproval approval, FoundgineGatewayApprovalEvidence evidence);

    Optional<FoundgineGatewayExportApproval> find(String handleDigest);

    /**
     * Compare-and-swap: replaces the record and appends the evidence only if the stored version still equals
     * {@code expectedVersion}. Returns false, writing nothing, otherwise.
     */
    boolean tryUpdate(long expectedVersion, FoundgineGatewayExportApproval next,
            FoundgineGatewayApprovalEvidence evidence);

    void appendEvidence(FoundgineGatewayApprovalEvidence evidence);
}
