package com.foundgine.extensions.temporal.contracts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record FoundgineProcessResult(String outcome, Map<String, String> outputs, String failure, java.util.List<FoundgineDomainMetadataStatus> domainMetadata) {
    public FoundgineProcessResult {
        outputs = Collections.unmodifiableMap(new LinkedHashMap<>(outputs == null ? Map.of() : outputs));
        domainMetadata = java.util.List.copyOf(domainMetadata == null ? java.util.List.of() : domainMetadata);
    }

    public FoundgineProcessResult(String outcome, Map<String, String> outputs) { this(outcome, outputs, null, java.util.List.of()); }
    public FoundgineProcessResult(String outcome, Map<String, String> outputs, String failure) { this(outcome, outputs, failure, java.util.List.of()); }
}
