package com.foundgine.runtime.configuration;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Converts source values (DB or API) to the YAML v1 semantic property types. Conversion is strict and
 * locale-independent: lossy conversions (fractional to integer, out of range, NaN/Infinity) fail closed.
 * The C# converter implements the same table; both are covered by the same vectors.
 */
public final class FoundgineYamlValueConverter {
    private static final Pattern ZONED = Pattern.compile("(Z|[+-]\\d{2}:\\d{2})$");
    private static final Pattern UUID_D = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private FoundgineYamlValueConverter() {}

    public static Object convert(Object value, String type, boolean nullable, String path) {
        if (value == null) {
            if (nullable) return null;
            throw fail(path, type, "null is not allowed");
        }
        switch (type) {
            case "string":
                if (value instanceof String || value instanceof UUID) return value.toString();
                if (value instanceof Boolean || value instanceof Number) return value instanceof BigDecimal d ? d.toPlainString() : value.toString();
                throw fail(path, type, "unsupported source value");
            case "boolean":
                if (value instanceof Boolean) return value;
                if (value instanceof String s && s.equalsIgnoreCase("true")) return Boolean.TRUE;
                if (value instanceof String s && s.equalsIgnoreCase("false")) return Boolean.FALSE;
                throw fail(path, type, "expected true or false");
            case "int32": {
                long number = toInteger(value, path, type);
                if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) throw fail(path, type, "value is out of range");
                return (int) number;
            }
            case "int64": return toInteger(value, path, type);
            case "decimal": return toDecimal(value, path, type);
            case "float32": {
                double number = finite(toDouble(value, path, type), path, type, Float.MAX_VALUE);
                return (float) number;
            }
            case "float64": return finite(toDouble(value, path, type), path, type, Double.MAX_VALUE);
            case "uuid":
                if (value instanceof UUID) return value;
                if (value instanceof String s && UUID_D.matcher(s).matches()) return UUID.fromString(s);
                throw fail(path, type, "expected a canonical UUID");
            case "date":
                if (value instanceof LocalDate) return value;
                if (value instanceof String s) {
                    try { return LocalDate.parse(s, DateTimeFormatter.ISO_LOCAL_DATE); } catch (DateTimeParseException ignored) { }
                }
                throw fail(path, type, "expected yyyy-MM-dd");
            case "time":
                if (value instanceof LocalTime) return value;
                if (value instanceof String s) {
                    try { return LocalTime.parse(s, DateTimeFormatter.ISO_LOCAL_TIME); } catch (DateTimeParseException ignored) { }
                }
                throw fail(path, type, "expected HH:mm:ss");
            case "datetime":
                if (value instanceof OffsetDateTime o) return o.withOffsetSameInstant(ZoneOffset.UTC);
                if (value instanceof String s && ZONED.matcher(s).find()) {
                    try { return OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).withOffsetSameInstant(ZoneOffset.UTC); }
                    catch (DateTimeParseException ignored) { }
                }
                throw fail(path, type, "expected an RFC 3339 timestamp with an explicit offset");
            case "binary":
                if (value instanceof byte[]) return value;
                if (value instanceof String s) {
                    try { return Base64.getDecoder().decode(s); } catch (IllegalArgumentException ignored) { }
                }
                throw fail(path, type, "expected bytes or base64");
            case "object":
                if (value instanceof Map) return value;
                throw fail(path, type, "expected an object");
            case "array":
                if (value instanceof Iterable || value instanceof Object[]) return value;
                throw fail(path, type, "expected an array");
            default:
                throw fail(path, type, "unknown semantic type");
        }
    }

    private static long toInteger(Object value, String path, String type) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return ((Number) value).longValue();
        try {
            if (value instanceof BigInteger b) return b.longValueExact();
            if (value instanceof BigDecimal d) return d.longValueExact();
            if (value instanceof Double || value instanceof Float) {
                double d = ((Number) value).doubleValue();
                if (Double.isFinite(d) && d == Math.rint(d) && Math.abs(d) <= 9.2e18) return (long) d;
            }
            if (value instanceof String s && s.matches("[+-]?\\d{1,19}")) return Long.parseLong(s);
        } catch (ArithmeticException | NumberFormatException ignored) { }
        throw fail(path, type, "expected a whole number in range");
    }

    private static BigDecimal toDecimal(Object value, String path, String type) {
        try {
            if (value instanceof BigDecimal d) return d;
            if (value instanceof BigInteger b) return new BigDecimal(b);
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
                return BigDecimal.valueOf(((Number) value).longValue());
            if ((value instanceof Double || value instanceof Float) && Double.isFinite(((Number) value).doubleValue()))
                return new BigDecimal(value.toString());
            if (value instanceof String s && !s.isBlank() && !s.strip().equalsIgnoreCase("nan")
                    && !s.strip().toLowerCase().contains("infinity")) return new BigDecimal(s.strip());
        } catch (NumberFormatException ignored) { }
        throw fail(path, type, "expected a finite number");
    }

    private static double toDouble(Object value, String path, String type) {
        if (value instanceof Number n && !(value instanceof BigDecimal) && !(value instanceof BigInteger)) return n.doubleValue();
        if (value instanceof BigDecimal || value instanceof BigInteger) return ((Number) value).doubleValue();
        if (value instanceof String s) {
            try { return Double.parseDouble(s.strip()); } catch (NumberFormatException ignored) { }
        }
        throw fail(path, type, "expected a finite number");
    }

    private static double finite(double value, String path, String type, double max) {
        if (!Double.isFinite(value) || Math.abs(value) > max) throw fail(path, type, "value is not finite or out of range");
        return value;
    }

    private static FoundgineYamlConversionException fail(String path, String type, String reason) {
        return new FoundgineYamlConversionException(path, type, reason);
    }
}
