package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The event envelope (schema version 2). Same fields, kinds and validation as the Python and C# runtimes. */
public final class Envelope {
    private Envelope() {}

    public static final List<String> REQUIRED_FIELDS =
            List.of("id", "type", "schemaVersion", "tenant", "model", "origin", "aggregate", "timestamp", "data");
    private static final List<String> KINDS = List.of("upserted", "deleted", "snapshot");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    public static Map<String, Object> build(String model, String kind, Map<String, Object> service, String instance, String aggregate,
                                            long version, Map<String, Object> data, String correlationId, String causationId, String tenant) {
        int at = model.indexOf('@');
        var name = at < 0 ? model : model.substring(0, at);
        var modelVersion = at < 0 ? "" : model.substring(at + 1);
        var id = UUID.randomUUID().toString();
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("id", id);
        envelope.put("type", name + "." + kind);
        envelope.put("schemaVersion", (long) Tenancy.ENVELOPE_VERSION);
        envelope.put("tenant", Tenancy.check(tenant));
        envelope.put("model", mapOf("name", name, "version", modelVersion));
        envelope.put("origin", mapOf("serviceId", SyncPlan.str(service, "id"), "instanceId", instance));
        envelope.put("aggregate", mapOf("id", aggregate, "version", version));
        envelope.put("correlationId", correlationId != null && !correlationId.isEmpty() ? correlationId : id);
        envelope.put("causationId", causationId);
        envelope.put("timestamp", TIMESTAMP.format(Instant.now()));
        envelope.put("data", data);
        return envelope;
    }

    private static Map<String, Object> mapOf(Object... pairs) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    public static String kind(Map<String, Object> envelope) {
        var type = (String) envelope.get("type");
        return type.substring(type.lastIndexOf('.') + 1);
    }

    public static ParsedEvent parse(byte[] value) {
        Object node;
        try {
            var text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
            node = Json.parse(text);
        } catch (CharacterCodingException | RuntimeException error) {
            throw new InvalidEventException("not JSON: " + error.getMessage());
        }
        if (!(node instanceof Map<?, ?>)) throw new InvalidEventException("envelope is not an object");
        var root = SyncPlan.map(node);
        var missing = REQUIRED_FIELDS.stream().filter(f -> !root.containsKey(f)).toList();
        if (!missing.isEmpty()) throw new InvalidEventException("envelope fields missing: " + missing);
        var schema = integer(root.get("schemaVersion"));
        if (schema == null || schema != Tenancy.ENVELOPE_VERSION)
            throw new InvalidEventException("unsupported envelope schemaVersion " + root.get("schemaVersion"));
        try {
            var id = UUID.fromString(text(root.get("id")));
            if (!(root.get("tenant") instanceof String tenantText)) throw new IllegalArgumentException("tenant is not a string");
            var tenant = Tenancy.check(tenantText);
            var model = SyncPlan.map(root.get("model"));
            var origin = SyncPlan.map(root.get("origin"));
            var aggregate = SyncPlan.map(root.get("aggregate"));
            var version = integer(aggregate.get("version"));
            if (version == null) throw new IllegalArgumentException("aggregate version is not an integer");
            var type = text(root.get("type"));
            var kind = type.substring(type.lastIndexOf('.') + 1);
            if (!KINDS.contains(kind)) throw new InvalidEventException("unknown event type '" + type + "'");
            if (!(root.get("data") instanceof Map<?, ?>)) throw new InvalidEventException("data is not an object");
            return new ParsedEvent(root, id, tenant, text(model.get("name")) + "@" + text(model.get("version")),
                    text(origin.get("serviceId")), text(origin.get("instanceId")), text(aggregate.get("id")), version, kind,
                    SyncPlan.map(root.get("data")));
        } catch (InvalidEventException e) {
            throw e;
        } catch (RuntimeException error) {
            throw new InvalidEventException("malformed envelope: " + error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    private static String text(Object node) {
        if (node instanceof String s) return s;
        if (node instanceof Number || node instanceof Boolean) return node instanceof BigDecimal d ? d.toPlainString() : String.valueOf(node);
        throw new IllegalArgumentException("expected a scalar");
    }

    private static Long integer(Object node) {
        try {
            if (node instanceof BigDecimal d) return d.stripTrailingZeros().scale() <= 0 ? d.longValueExact() : null;
            if (node instanceof Number n) return n.longValue();
            if (node instanceof String s) return Long.parseLong(s);
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
        return null;
    }
}
