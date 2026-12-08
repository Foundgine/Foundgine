package com.foundgine.providers.cache.invalidation;

import com.foundgine.providers.json.FoundgineJson;
import com.foundgine.providers.outbox.FoundgineOutboxMessage;
import com.foundgine.runtime.execution.ResultCacheInvalidation;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Wire format of a result-cache invalidation on the transactional outbox
 * ({@code foundgine-result-cache-invalidation-v1}). Byte-compatible with the C# implementation and checked against
 * {@code src/conformance/result-cache-invalidation.json}. {@code occurredAt} is written as a UTC instant with seven
 * fractional digits; any ISO-8601 instant is accepted on read. Unknown fields are ignored on read.
 */
public final class ResultCacheInvalidationMessages {
    public static final String TOPIC = "foundgine.result-cache.invalidated";
    public static final int VERSION = 1;
    public static final String DEFAULT_TENANT_ID = "foundgine-cache";
    /** Untrusted input from a broker: anything larger is refused before parsing. */
    public static final int MAX_PAYLOAD_BYTES = 2048;

    private static final Pattern GUID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final DateTimeFormatter INSTANT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSS'Z'");

    private ResultCacheInvalidationMessages() { }

    /** The outbox message id is the event id, so enqueueing the same event twice is idempotent. */
    public static FoundgineOutboxMessage toMessage(ResultCacheInvalidation invalidation, String tenantId) {
        if (invalidation == null) throw new IllegalArgumentException("invalidation is required");
        if (tenantId == null || tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("foundgine-cache-namespace", invalidation.namespace());
        headers.put("foundgine-content-version", Integer.toString(VERSION));
        return new FoundgineOutboxMessage(invalidation.eventId(), tenantId, TOPIC, toJson(invalidation),
                invalidation.namespace(), invalidation.eventId().toString(), headers, invalidation.occurredAt());
    }

    public static FoundgineOutboxMessage toMessage(ResultCacheInvalidation invalidation) {
        return toMessage(invalidation, DEFAULT_TENANT_ID);
    }

    public static String toJson(ResultCacheInvalidation invalidation) {
        if (invalidation == null) throw new IllegalArgumentException("invalidation is required");
        var sb = new StringBuilder(192);
        sb.append("{\"v\":").append(VERSION).append(",\"eventId\":");
        FoundgineJson.writeString(sb, invalidation.eventId().toString());
        sb.append(",\"namespace\":");
        FoundgineJson.writeString(sb, invalidation.namespace());
        sb.append(",\"origin\":");
        FoundgineJson.writeString(sb, invalidation.originReplicaId());
        sb.append(",\"originApplied\":").append(invalidation.originApplied());
        sb.append(",\"occurredAt\":");
        FoundgineJson.writeString(sb, INSTANT.format(invalidation.occurredAt().atOffset(ZoneOffset.UTC)));
        return sb.append('}').toString();
    }

    /** @throws IllegalArgumentException the payload is not a valid v1 invalidation; never retry such a message */
    public static ResultCacheInvalidation parse(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) throw new IllegalArgumentException("Empty cache invalidation payload.");
        if (payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("Cache invalidation payload is too large.");
        Object parsed = FoundgineJson.parse(payloadJson);
        if (!(parsed instanceof Map<?, ?> root)) throw new IllegalArgumentException("Cache invalidation payload must be an object.");
        if (!(root.get("v") instanceof Long version) || version != VERSION)
            throw new IllegalArgumentException("Unsupported cache invalidation version.");
        String id = requiredString(root, "eventId");
        if (!GUID.matcher(id).matches()) throw new IllegalArgumentException("Invalid eventId.");
        UUID eventId = UUID.fromString(id);
        if (eventId.getMostSignificantBits() == 0 && eventId.getLeastSignificantBits() == 0)
            throw new IllegalArgumentException("Invalid eventId.");
        String namespace = requiredString(root, "namespace");
        String origin = requiredString(root, "origin");
        if (namespace.isBlank() || origin.isBlank()) throw new IllegalArgumentException("namespace and origin must not be blank.");
        if (!(root.get("originApplied") instanceof Boolean applied))
            throw new IllegalArgumentException("originApplied must be a boolean.");
        try {
            var at = OffsetDateTime.parse(requiredString(root, "occurredAt")).toInstant();
            return new ResultCacheInvalidation(eventId, namespace, origin, applied, at);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid occurredAt.", e);
        }
    }

    private static String requiredString(Map<?, ?> root, String name) {
        if (!(root.get(name) instanceof String s)) throw new IllegalArgumentException("Missing string field '" + name + "'.");
        return s;
    }
}
