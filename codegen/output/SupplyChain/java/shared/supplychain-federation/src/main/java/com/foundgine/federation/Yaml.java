package com.foundgine.federation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dependency-free reader for the YAML subset used by the federation definitions: block mappings and sequences,
 * plain/single/double-quoted scalars, flow sequences and flow mappings, and comments. Scalars stay strings;
 * consumers convert them. Anchors, tags, multi-document streams and block scalars are rejected.
 */
public final class Yaml {
    private Yaml() {}

    /** Deepest block or flow nesting accepted. The reader recurses, so an unbounded file could overflow the stack. */
    public static final int MAX_DEPTH = 64;

    private static final class Line {
        int indent; String text; final int number;
        Line(int indent, String text, int number) { this.indent = indent; this.text = text; this.number = number; }
    }

    public static Object parse(String source) {
        if (source.startsWith("\uFEFF")) source = source.substring(1); // a byte-order mark is not content
        var lines = new ArrayList<Line>();
        var raw = source.replace("\r\n", "\n").split("\n", -1);
        for (int i = 0; i < raw.length; i++) {
            var line = raw[i];
            if (line.substring(indentOf(line)).startsWith("\t"))
                throw error(i + 1, "tabs are not allowed for indentation");
            var text = stripComment(line);
            if (text.isBlank()) continue;
            if (text.trim().equals("---") || text.trim().equals("...")) throw error(i + 1, "multi-document streams are not supported");
            lines.add(new Line(indentOf(text), text.trim(), i + 1));
        }
        if (lines.isEmpty()) return new LinkedHashMap<String, Object>();
        var cursor = new int[] {0, 0}; // [position, current block depth]
        var value = block(lines, cursor, lines.get(0).indent);
        if (cursor[0] != lines.size()) throw error(lines.get(cursor[0]).number, "unexpected indentation");
        return value;
    }

    private static Object block(List<Line> lines, int[] cursor, int indent) {
        var first = lines.get(cursor[0]);
        if (++cursor[1] > MAX_DEPTH) throw error(first.number, "nesting deeper than " + MAX_DEPTH + " levels");
        try { return isItem(first.text) ? sequence(lines, cursor, indent) : mapping(lines, cursor, indent); }
        finally { cursor[1]--; }
    }

    private static List<Object> sequence(List<Line> lines, int[] cursor, int indent) {
        var result = new ArrayList<Object>();
        while (cursor[0] < lines.size()) {
            var line = lines.get(cursor[0]);
            if (line.indent < indent || (line.indent == indent && !isItem(line.text))) break;
            if (line.indent > indent) throw error(line.number, "bad sequence indentation");
            var item = line.text.equals("-") ? "" : line.text.substring(2).trim();
            if (item.isEmpty()) {
                cursor[0]++;
                if (cursor[0] < lines.size() && lines.get(cursor[0]).indent > indent)
                    result.add(block(lines, cursor, lines.get(cursor[0]).indent));
                else result.add(null);
            } else if (keyEnd(item) > 0 && !item.startsWith("[") && !item.startsWith("{")) {
                line.indent = indent + (line.text.length() - line.text.substring(1).stripLeading().length());
                line.text = item;
                result.add(mapping(lines, cursor, line.indent));
            } else {
                result.add(scalar(item, line.number));
                cursor[0]++;
            }
        }
        return result;
    }

    private static Map<String, Object> mapping(List<Line> lines, int[] cursor, int indent) {
        var result = new LinkedHashMap<String, Object>();
        while (cursor[0] < lines.size()) {
            var line = lines.get(cursor[0]);
            if (line.indent < indent) break;
            if (line.indent > indent || isItem(line.text)) throw error(line.number, "bad mapping indentation");
            int end = keyEnd(line.text);
            if (end <= 0) throw error(line.number, "expected 'key: value'");
            var key = unquote(line.text.substring(0, end).trim(), line.number);
            if (result.containsKey(key)) throw error(line.number, "duplicate key '" + key + "'");
            var rest = line.text.substring(end + 1).trim();
            cursor[0]++;
            if (!rest.isEmpty()) result.put(key, scalar(rest, line.number));
            else if (cursor[0] < lines.size() && lines.get(cursor[0]).indent > indent)
                result.put(key, block(lines, cursor, lines.get(cursor[0]).indent));
            else if (cursor[0] < lines.size() && lines.get(cursor[0]).indent == indent && isItem(lines.get(cursor[0]).text))
                result.put(key, sequence(lines, cursor, indent));
            else result.put(key, null);
        }
        return result;
    }

    private static Object scalar(String text, int number) {
        if (text.startsWith("[") || text.startsWith("{")) {
            var parser = new Flow(text, number);
            var value = parser.value();
            parser.ws();
            if (parser.i != text.length()) throw error(number, "unexpected text after flow value");
            return value;
        }
        if (text.startsWith("&") || text.startsWith("*") || text.startsWith("!") || text.startsWith("|") || text.startsWith(">"))
            throw error(number, "anchors, aliases, tags and block scalars are not supported");
        return unquote(text, number);
    }

    private static String unquote(String text, int number) {
        if (text.length() >= 2 && text.startsWith("'") && text.endsWith("'"))
            return text.substring(1, text.length() - 1).replace("''", "'");
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\""))
            return unescape(text.substring(1, text.length() - 1), number);
        if (text.startsWith("'") || text.startsWith("\"")) throw error(number, "unterminated quoted scalar");
        return text;
    }

    /** Decodes the body of a double-quoted scalar in one pass, so an escaped backslash can never be re-read as the start of another escape. */
    private static String unescape(String inner, int number) {
        var b = new StringBuilder();
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c != '\\') { b.append(c); continue; }
            if (++i >= inner.length()) throw error(number, "unterminated quoted scalar");
            b.append(escapeChar(inner.charAt(i), number));
        }
        return b.toString();
    }

    private static char escapeChar(char e, int number) {
        return switch (e) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '\\' -> '\\';
            case '"' -> '"';
            default -> throw error(number, "unsupported escape '\\" + e + "'");
        };
    }

    private static boolean isItem(String text) { return text.equals("-") || text.startsWith("- "); }

    /** Index of the ':' that ends a mapping key, or -1. Quoted keys are honoured. */
    private static int keyEnd(String text) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; continue; }
            if ((c == '\'' || c == '"') && i == 0) { quote = c; continue; }
            if (c == '[' || c == '{') return -1;
            if (c == ':' && (i + 1 == text.length() || text.charAt(i + 1) == ' ')) return i;
        }
        return -1;
    }

    /** Removes a trailing comment. A quote only opens a quoted scalar where a scalar can start, so the apostrophe in "Customer's" does not. */
    private static String stripComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (quote == '"' && c == '\\') { i++; continue; }
                if (c == quote) {
                    if (quote == '\'' && i + 1 < line.length() && line.charAt(i + 1) == '\'') { i++; continue; }
                    quote = 0;
                }
                continue;
            }
            if ((c == '\'' || c == '"') && opensQuote(line, i)) quote = c;
            else if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ')) return line.substring(0, i).stripTrailing();
        }
        return line.stripTrailing();
    }

    private static boolean opensQuote(String line, int i) {
        int j = i - 1;
        while (j >= 0 && line.charAt(j) == ' ') j--;
        if (j < 0) return true;
        char p = line.charAt(j);
        return p == ':' || p == '-' || p == '[' || p == '{' || p == ',';
    }

    private static int indentOf(String line) { int i = 0; while (i < line.length() && line.charAt(i) == ' ') i++; return i; }

    private static IllegalArgumentException error(int line, String message) {
        return new IllegalArgumentException("YAML line " + line + ": " + message);
    }

    private static final class Flow {
        final String s; final int number; int i; int depth;
        Flow(String s, int number) { this.s = s; this.number = number; }
        void ws() { while (i < s.length() && s.charAt(i) == ' ') i++; }
        Object value() {
            if (++depth > MAX_DEPTH) throw error(number, "nesting deeper than " + MAX_DEPTH + " levels");
            try { return value0(); } finally { depth--; }
        }
        private Object value0() {
            ws();
            if (i >= s.length()) throw error(number, "unexpected end of flow value");
            char c = s.charAt(i);
            if (c == '[') {
                i++; var list = new ArrayList<Object>(); ws();
                if (peek(']')) { i++; return list; }
                while (true) { list.add(value()); ws(); if (peek(',')) { i++; continue; } expect(']'); return list; }
            }
            if (c == '{') {
                i++; var map = new LinkedHashMap<String, Object>(); ws();
                if (peek('}')) { i++; return map; }
                while (true) {
                    ws(); var key = String.valueOf(atom(true)); ws(); expect(':');
                    if (map.put(key, value()) != null) throw error(number, "duplicate key '" + key + "'");
                    ws(); if (peek(',')) { i++; continue; } expect('}'); return map;
                }
            }
            return atom(false);
        }
        Object atom(boolean key) {
            ws();
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int start = i++; var b = new StringBuilder();
                while (true) {
                    if (i >= s.length()) throw error(number, "unterminated quoted scalar");
                    char d = s.charAt(i++);
                    if (d == c) { if (c == '\'' && i < s.length() && s.charAt(i) == '\'') { b.append('\''); i++; continue; } break; }
                    if (c == '"' && d == '\\' && i < s.length()) { b.append(escapeChar(s.charAt(i++), number)); continue; }
                    b.append(d);
                }
                if (start < 0) throw new IllegalStateException();
                return b.toString();
            }
            int start = i;
            while (i < s.length()) {
                char d = s.charAt(i);
                if (d == ',' || d == ']' || d == '}' || (key && d == ':')) break;
                if (d == ':' && i + 1 < s.length() && s.charAt(i + 1) == ' ' && !key) break;
                i++;
            }
            var text = s.substring(start, i).trim();
            if (text.isEmpty()) throw error(number, "empty flow scalar");
            return text;
        }
        boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }
        void expect(char c) { ws(); if (!peek(c)) throw error(number, "expected '" + c + "'"); i++; }
    }
}
