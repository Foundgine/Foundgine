package com.foundgine.providers.gateway.approvals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Single-process development store. Not durable, not shared across replicas. */
public final class InMemoryFoundgineGatewayExportApprovalStore implements IFoundgineGatewayExportApprovalStore {
    private final Map<String, FoundgineGatewayExportApproval> entries = new HashMap<>();
    private final List<FoundgineGatewayApprovalEvidence> evidence = new ArrayList<>();

    /** Development-only evidence view; this is not durable audit storage. */
    public synchronized List<FoundgineGatewayApprovalEvidence> evidence() {
        return List.copyOf(evidence);
    }

    @Override public synchronized void create(
            FoundgineGatewayExportApproval approval, FoundgineGatewayApprovalEvidence item) {
        if (entries.putIfAbsent(approval.handleDigest(), approval) != null)
            throw new IllegalStateException("Export approval handle collision.");
        evidence.add(item);
    }

    @Override public synchronized Optional<FoundgineGatewayExportApproval> find(String handleDigest) {
        return Optional.ofNullable(entries.get(handleDigest));
    }

    @Override public synchronized boolean tryUpdate(long expectedVersion, FoundgineGatewayExportApproval next,
            FoundgineGatewayApprovalEvidence item) {
        var current = entries.get(next.handleDigest());
        if (current == null || current.version() != expectedVersion) return false;
        entries.put(next.handleDigest(), next);
        evidence.add(item);
        return true;
    }

    @Override public synchronized void appendEvidence(FoundgineGatewayApprovalEvidence item) {
        evidence.add(item);
    }
}
