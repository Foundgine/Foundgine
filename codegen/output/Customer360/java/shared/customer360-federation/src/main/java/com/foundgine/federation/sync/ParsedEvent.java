package com.foundgine.federation.sync;

import java.util.Map;
import java.util.UUID;

/** An accepted, validated event envelope (version 2: tenant is required). */
public record ParsedEvent(Map<String, Object> raw, UUID id, String tenant, String model, String originService, String originInstance,
                          String aggregateId, long version, String kind, Map<String, Object> data) {
    public String correlationId() { return raw.get("correlationId") instanceof String s ? s : null; }
}
