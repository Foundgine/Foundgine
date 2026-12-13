package com.foundgine.federation;

import java.util.List;
import java.util.Map;

/** Versioned metadata published by a domain host and pinned by the federation definition. */
public record DomainMetadata(String domain, String version, String fingerprint, List<String> models,
                             Map<String, List<String>> capabilities) {}
