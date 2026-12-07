package com.foundgine.runtime.controlplane.toolregistry;

import com.foundgine.runtime.controlplane.riskscoring.RiskScore;

import java.util.List;

/** <p> Declares that a tool exists and what it's capable of, independent of any particular call. */
public record ToolDescriptor(
        String toolName,
        List<String> capabilities,
        RiskScore.RiskTier defaultRiskTier,
        ToolStatus status) {

    /** Lifecycle status of a registered tool. */
    public enum ToolStatus {
        ACTIVE,
        DEPRECATED,
        DISABLED
    }

    public ToolDescriptor {
        capabilities = List.copyOf(capabilities);
    }
}
