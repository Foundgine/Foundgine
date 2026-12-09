package com.enterprise.orchestration.plan;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Plan expression language (docs/workflow-execution-contract.md, "Expressions"). Parsed once, evaluated against the named
 * roots. A path through null yields null; a path through a non-object is a plan error. {@code ||}, {@code &&} and {@code ?:}
 * short-circuit. Lexical rules are ASCII-only so every runtime tokenizes identically.
 */
public final class Expr {
    private Expr() {}

    public interface Node { Object eval(Map<String, Object> roots); }

    public static Node parse(String text) {
        var p = new Parser(text);
        var n = p.expr();
        p.ws();
        if (p.i != text.length()) throw p.fail("unexpected trailing input");
        return n;
    }

    private static boolean bool(Object v, String op) { return Values.truthy(v, "'" + op + "'"); }

    private static BigDecimal num(Object v, String op) {
        if (v instanceof Number n) return Values.toDecimal(n);
        throw new PlanError("'" + op + "' expects numbers but found " + Values.describe(v));
    }

    private static final class Parser {
        final String s;
        int i;
        Parser(String s) { this.s = s; }

        PlanError fail(String m) { return new PlanError("Expression '" + s + "': " + m + " at offset " + i); }
        void ws() { while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++; }
        boolean peek(String t) { ws(); return s.startsWith(t, i); }
        boolean eat(String t) { if (peek(t)) { i += t.length(); return true; } return false; }
        void expect(String t) { if (!eat(t)) throw fail("'" + t + "' expected"); }
        static boolean digit(char c) { return c >= '0' && c <= '9'; }
        static boolean idStart(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_'; }

        Node expr() {
            var c = or();
            if (peek("?")) {
                i++;
                var a = expr();
                expect(":");
                var b = expr();
                return r -> bool(c.eval(r), "?:") ? a.eval(r) : b.eval(r);
            }
            return c;
        }

        Node or() {
            var l = and();
            while (eat("||")) { var a = l; var b = and(); l = r -> bool(a.eval(r), "||") || bool(b.eval(r), "||"); }
            return l;
        }

        Node and() {
            var l = eq();
            while (eat("&&")) { var a = l; var b = eq(); l = r -> bool(a.eval(r), "&&") && bool(b.eval(r), "&&"); }
            return l;
        }

        Node eq() {
            var l = rel();
            while (true) {
                boolean same = eat("==");
                if (!same && !eat("!=")) return l;
                var a = l; var b = rel(); boolean isEq = same;
                l = r -> Values.valueEquals(a.eval(r), b.eval(r)) == isEq;
            }
        }

        Node rel() {
            var l = add();
            while (true) {
                String op = eat("<=") ? "<=" : eat(">=") ? ">=" : eat("<") ? "<" : eat(">") ? ">" : null;
                if (op == null) return l;
                var a = l; var b = add(); var o = op;
                l = r -> {
                    int c = num(a.eval(r), o).compareTo(num(b.eval(r), o));
                    return switch (o) { case "<" -> c < 0; case "<=" -> c <= 0; case ">" -> c > 0; default -> c >= 0; };
                };
            }
        }

        Node add() {
            var l = unary();
            while (eat("+")) {
                var a = l; var b = unary();
                l = r -> {
                    var x = a.eval(r); var y = b.eval(r);
                    if (x instanceof Number m && y instanceof Number n) return Values.toDecimal(m).add(Values.toDecimal(n));
                    if (x instanceof CharSequence m && y instanceof CharSequence n) return m.toString() + n;
                    throw new PlanError("'+' expects two numbers or two strings but found " + Values.describe(x) + " and " + Values.describe(y));
                };
            }
            return l;
        }

        Node unary() {
            if (peek("!") && !peek("!=")) { i++; var n = unary(); return r -> !bool(n.eval(r), "!"); }
            return primary();
        }

        Node primary() {
            ws();
            if (i >= s.length()) throw fail("unexpected end");
            char c = s.charAt(i);
            if (c == '(') { i++; var n = expr(); expect(")"); return n; }
            if (c == '\'') { var lit = string(); return r -> lit; }
            if (digit(c) || (c == '-' && i + 1 < s.length() && digit(s.charAt(i + 1)))) { var lit = number(); return r -> lit; }
            if (!idStart(c)) throw fail("unexpected '" + c + "'");
            var word = ident();
            switch (word) {
                case "true": return r -> Boolean.TRUE;
                case "false": return r -> Boolean.FALSE;
                case "null": return r -> null;
                default: break;
            }
            if (peek("(")) return call(word);
            var path = new ArrayList<String>();
            while (i < s.length() && s.charAt(i) == '.') {
                i++;
                if (i >= s.length() || !idStart(s.charAt(i))) throw fail("name expected after '.'");
                path.add(ident());
            }
            return r -> {
                if (!r.containsKey(word)) throw new PlanError("Expression '" + s + "': unknown name '" + word + "'");
                Object cur = r.get(word);
                for (var seg : path) {
                    if (cur == null) return null;
                    if (!(cur instanceof Map<?, ?> m)) throw new PlanError("Expression '" + s + "': cannot read '" + seg + "' of " + Values.describe(cur));
                    cur = m.get(seg);
                }
                return cur;
            };
        }

        Node call(String fn) {
            i++;
            var args = new ArrayList<Node>();
            if (!peek(")")) { do args.add(expr()); while (eat(",")); }
            expect(")");
            int n = args.size();
            switch (fn) {
                case "blank": if (n != 1) throw fail("blank() takes 1 argument"); return r -> Values.blank(args.get(0).eval(r));
                case "size": if (n != 1) throw fail("size() takes 1 argument"); return r -> {
                    var v = args.get(0).eval(r);
                    if (v == null) return BigDecimal.ZERO;
                    if (v instanceof CharSequence cs) return BigDecimal.valueOf(cs.length());
                    if (v instanceof List<?> l) return BigDecimal.valueOf(l.size());
                    if (v instanceof Map<?, ?> m) return BigDecimal.valueOf(m.size());
                    throw new PlanError("size() expects a string, array or object but found " + Values.describe(v));
                };
                case "coalesce": if (n < 1) throw fail("coalesce() takes at least 1 argument"); return r -> {
                    for (var a : args) { var v = a.eval(r); if (v != null) return v; }
                    return null;
                };
                default: throw fail("unknown function '" + fn + "'");
            }
        }

        String ident() {
            int st = i;
            while (i < s.length() && (idStart(s.charAt(i)) || digit(s.charAt(i)))) i++;
            return s.substring(st, i);
        }

        String string() {
            var sb = new StringBuilder();
            i++;
            while (true) {
                if (i >= s.length()) throw fail("unterminated string");
                char c = s.charAt(i++);
                if (c == '\'') return sb.toString();
                if (c == '\\') { if (i >= s.length()) throw fail("unterminated string"); c = s.charAt(i++); }
                sb.append(c);
            }
        }

        BigDecimal number() {
            int st = i++;
            while (i < s.length() && digit(s.charAt(i))) i++;
            if (i + 1 < s.length() && s.charAt(i) == '.' && digit(s.charAt(i + 1))) { i++; while (i < s.length() && digit(s.charAt(i))) i++; }
            return new BigDecimal(s.substring(st, i));
        }
    }
}
