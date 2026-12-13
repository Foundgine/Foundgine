package com.foundgine.federation.sync;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Canonical values. A model value has one canonical form used for event payloads, for comparing a row with a stored row and for
 * binding: strings, {@link Long}, {@link Boolean}, and decimals/dates/timestamps as text (no float drift). Decimals, dates and
 * timestamps are bound as text and cast in SQL, and read back as text, so no driver-specific type mapping is involved.
 */
public final class Values {
    private Values() {}

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSS'Z'").withZone(ZoneOffset.UTC);

    /** A YAML/JSON/Java value to the canonical form of the column's model type. */
    public static Object normalize(Map<String, Object> column, Object value) {
        if (value == null) return null;
        switch (SyncPlan.str(column, "type")) {
            case "decimal": return (value instanceof BigDecimal d ? d : new BigDecimal(String.valueOf(value))).toPlainString();
            case "date": return value instanceof LocalDate d ? d.toString() : LocalDate.parse(String.valueOf(value)).toString();
            case "datetime": return timestamp(value instanceof OffsetDateTime o ? o.toInstant() : parseInstant(String.valueOf(value)));
            case "int32": case "int64": return value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value));
            case "bool": case "boolean": return value instanceof Boolean b ? b : "true".equalsIgnoreCase(String.valueOf(value));
            default: return String.valueOf(value);
        }
    }

    private static Instant parseInstant(String text) {
        try { return OffsetDateTime.parse(text).toInstant(); }
        catch (RuntimeException notOffset) { return java.time.LocalDateTime.parse(text).toInstant(ZoneOffset.UTC); }
    }

    private static String timestamp(Instant instant) { return TIMESTAMP.format(instant); }

    /** A value read with {@link #readExpression} back to the canonical form. */
    public static Object fromDb(Map<String, Object> column, Object value) {
        if (value == null) return null;
        if (value instanceof String s) return "datetime".equals(column.get("type")) ? normalize(column, s) : s;
        if (value instanceof Boolean b) return b;
        return ((Number) value).longValue();
    }

    /** The SELECT expression of a column: decimals, dates and timestamps are read as text. */
    public static String readExpression(Map<String, Object> column) {
        var quoted = Sql.q(SyncPlan.str(column, "column"));
        return switch (SyncPlan.str(column, "type")) { case "decimal", "date", "datetime" -> "CAST(" + quoted + " AS text)"; default -> quoted; };
    }

    /** Adds a canonical value as a parameter, cast to the column's SQL type where it travels as text. */
    public static String bind(Sql.Args args, Map<String, Object> column, Object value) {
        return switch (SyncPlan.str(column, "type")) {
            case "decimal" -> args.add(value, "numeric");
            case "date" -> args.add(value, "date");
            case "datetime" -> args.add(value, "timestamptz");
            default -> args.add(value);
        };
    }

    /** A JSON event value as a canonical object (strings, integers, booleans, null). */
    public static Object fromJson(Object node) {
        if (node instanceof BigDecimal d) return d.stripTrailingZeros().scale() <= 0 ? (Object) d.longValueExact() : d.toPlainString();
        if (node instanceof Number n) return n.longValue();
        return node;
    }

    public static Map<String, Object> toJson(Map<String, Object> table, Map<String, Object> row) {
        var json = new LinkedHashMap<String, Object>();
        for (var column : SyncPlan.objects(table.get("columns"))) {
            var property = SyncPlan.str(column, "property");
            json.put(property, row.get(property));
        }
        return json;
    }

    /** Both rows hold the same canonical values. */
    public static boolean same(Map<String, Object> a, Map<String, Object> b) {
        if (a.size() != b.size()) return false;
        for (var e : a.entrySet()) if (!b.containsKey(e.getKey()) || !Objects.equals(e.getValue(), b.get(e.getKey()))) return false;
        return true;
    }

    public static String aggregateId(Map<String, Object> table, Map<String, Object> data) {
        var parts = new java.util.ArrayList<String>();
        for (var k : SyncPlan.strings(table.get("key"))) parts.add(String.valueOf(data.get(k)));
        return String.join("|", parts);
    }
}
