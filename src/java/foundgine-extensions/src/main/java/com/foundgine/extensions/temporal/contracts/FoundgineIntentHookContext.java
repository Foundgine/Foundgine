package com.foundgine.extensions.temporal.contracts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything an intent hook can see. {@code input} carries the whole server-owned process: tenant, initiator, business
 * key, payload, grounded steps, federation declaration and identity anchors. {@code outcome} and {@code failure} are
 * null before the intent. {@code idempotencyKey} is stable across retries of the same hook.
 */
public record FoundgineIntentHookContext(String phase, FoundgineProcessInput input, Map<String, String> outputs,
        List<String> completedSteps, List<String> compensatedSteps, List<FoundgineDomainMetadataStatus> domainMetadata,
        String outcome, String failure, String idempotencyKey, int attempt) {
    public static final String BEFORE = "Before";
    public static final String AFTER = "After";

    public FoundgineIntentHookContext {
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs == null ? Map.of() : outputs));
        completedSteps = List.copyOf(completedSteps == null ? List.of() : completedSteps);
        compensatedSteps = List.copyOf(compensatedSteps == null ? List.of() : compensatedSteps);
        domainMetadata = List.copyOf(domainMetadata == null ? List.of() : domainMetadata);
    }
}
