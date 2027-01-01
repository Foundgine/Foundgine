package com.foundgine.providers.gateway.approvals;

import com.foundgine.core.semantic.SemanticRequest;
import java.time.Instant;

/** What an eligible approver sees before deciding. */
public record FoundgineGatewayExportReview(String exportId, SemanticRequest request, String requestedBy,
        Instant expiresAt, String planFingerprint) {}
