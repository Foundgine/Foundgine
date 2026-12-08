package com.foundgine.workflow;

import java.math.BigDecimal;
import java.util.*;

/**
 * A minimal JSON reader and canonical writer, so the library has no dependencies. Objects are LinkedHashMap, arrays are
 * ArrayList, numbers BigDecimal, plus String, Boolean and null. {@link #canonical} writes sorted keys and plain decimals;
 * WorkflowJson.Canonical in C# writes the same text for the same value.
 */
public final class Json {
    private Json() {}

    public static Object parse(String text) {
        var p = new Parser(text);
        p.ws();
        var v = p.value();
        p.ws();
        if (p.i != text.length()) throw new StitchingException("Unexpected text after JSON value.");
        return v;
    }

    private static final class Parser {
        final String s;
        int i;
        Parser(String s) { this.s = s; }

        void ws() { while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++; }

        char peek() {
            if (i >= s.length()) throw new StitchingException("Unexpected end of JSON.");
            return s.charAt(i);
        }

        void expect(char c) {
            if (peek() != c) throw new StitchingException("Expected '" + c + "' at " + i + ".");
            i++;
        }

        Object value() {
            ws();
            char c = peek();
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw new StitchingException("Unexpected character '" + c + "' at " + i + ".");
            return new BigDecimal(s.substring(start, i));
        }

        Map<String, Object> object() {
            var map = new LinkedHashMap<String, Object>();
            expect('{');
            ws();
            if (peek() == '}') { i++; return map; }
            while (true) {
                ws();
                var key = string();
                ws();
                expect(':');
                map.put(key, value());
                ws();
                if (peek() == ',') { i++; continue; }
                expect('}');
                return map;
            }
        }

        List<Object> array() {
            var list = new ArrayList<Object>();
            expect('[');
            ws();
            if (peek() == ']') { i++; return list; }
            while (true) {
                list.add(value());
                ws();
                if (peek() == ',') { i++; continue; }
                expect(']');
                return list;
            }
        }

        String string() {
            expect('"');
            var sb = new StringBuilder();
            while (true) {
                char c = peek();
                i++;
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                char e = peek();
                i++;
                switch (e) {
                    case '"', '\\', '/' -> sb.append(e);
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                    default -> throw new StitchingException("Bad escape '\\" + e + "'.");
                }
            }
        }
    }

    /** Plain decimal without trailing zeros: 7, 7.0 and 7.00 are all "7". */
    public static String number(Number n) {
        var d = n instanceof BigDecimal b ? b : new BigDecimal(n.toString());
        return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
    }

    /** Sorted keys, no whitespace; scalars as JSON. */
    public static String canonical(Object value) {
        var sb = new StringBuilder();
        write(sb, value);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object v) {
        if (v == null) sb.append("null");
        else if (v instanceof String s) quote(sb, s);
        else if (v instanceof Boolean b) sb.append(b ? "true" : "false");
        else if (v instanceof Number n) sb.append(number(n));
        else if (v instanceof Map<?, ?> m) {
            sb.append('{');
            var first = true;
            for (var k : new TreeMap<String, Object>(cast(m)).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                quote(sb, k.getKey());
                sb.append(':');
                write(sb, k.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            var first = true;
            for (var x : it) {
                if (!first) sb.append(',');
                first = false;
                write(sb, x);
            }
            sb.append(']');
        } else if (v instanceof Object[] arr) write(sb, Arrays.asList(arr));
        else throw new StitchingException("Cannot write " + v.getClass().getName() + " as JSON.");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) { return (Map<String, Object>) m; }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        sb.append('"');
    }
}
