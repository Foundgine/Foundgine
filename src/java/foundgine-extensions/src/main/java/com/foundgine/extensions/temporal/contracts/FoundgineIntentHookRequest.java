package com.foundgine.extensions.temporal.contracts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Workflow-to-activity payload of one intent hook invocation. */
public record FoundgineIntentHookRequest(String phase, FoundgineProcessInput input, Map<String, String> outputs,
        List<String> completedSteps, List<String> compensatedSteps, List<FoundgineDomainMetadataStatus> domainMetadata,
        String outcome, String failure) {
    public FoundgineIntentHookRequest {
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs == null ? Map.of() : outputs));
        completedSteps = List.copyOf(completedSteps == null ? List.of() : completedSteps);
        compensatedSteps = List.copyOf(compensatedSteps == null ? List.of() : compensatedSteps);
        domainMetadata = List.copyOf(domainMetadata == null ? List.of() : domainMetadata);
    }
}
