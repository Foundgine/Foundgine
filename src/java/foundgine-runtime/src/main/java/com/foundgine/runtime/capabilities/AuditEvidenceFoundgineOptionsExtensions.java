package com.foundgine.runtime.capabilities;

import com.foundgine.runtime.FoundgineOptions;

public final class AuditEvidenceFoundgineOptionsExtensions {
    private AuditEvidenceFoundgineOptionsExtensions() {}

    public static FoundgineOptions useAuditEvidence(FoundgineOptions options) {
        return options.enable(AuditEvidence.class, new AuditEvidence());
    }

    public static FoundgineOptions disableAuditEvidence(FoundgineOptions options) {
        return options.disable(AuditEvidence.class);
    }
}
