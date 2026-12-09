package com.foundgine.extensions.temporal.contracts;

import com.foundgine.workflow.IntentDomainMetadata;

/** Activity result with optional semantic envelope; required when the process step declares an integration. */
public record FoundgineOperationResult(String outputJson, IntentDomainMetadata.ActivityEnvelope metadata) {
    public FoundgineOperationResult() { this(null, null); }
    public FoundgineOperationResult(String outputJson) { this(outputJson, null); }
}
