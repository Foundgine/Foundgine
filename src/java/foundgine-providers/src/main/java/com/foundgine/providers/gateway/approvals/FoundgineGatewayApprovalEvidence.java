package com.foundgine.providers.gateway.approvals;

import java.time.Instant;
import java.util.Objects;

/**
 * Non-secret evidence committed with an approval and its outbox notification. {@code exportId} ties together the
 * evidence of one export approval; {@code requestedBy} is who asked for it, while {@code subject} is who acted.
 */
public record FoundgineGatewayApprovalEvidence(String eventId, String eventType, String subject,
        String tenant, String planFingerprint, Instant occurredAt, Instant expiresAt,
        String exportId, String requestedBy) {
    public FoundgineGatewayApprovalEvidence {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public FoundgineGatewayApprovalEvidence(String eventId, String eventType, String subject, String tenant,
            String planFingerprint, Instant occurredAt, Instant expiresAt) {
        this(eventId, eventType, subject, tenant, planFingerprint, occurredAt, expiresAt, null, null);
    }
}
