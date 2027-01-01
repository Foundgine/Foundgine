package com.foundgine.providers.gateway.approvals;

import java.time.Instant;

public record FoundgineGatewayExportReceipt(String handle, String exportId, Instant expiresAt, String planFingerprint) {}
