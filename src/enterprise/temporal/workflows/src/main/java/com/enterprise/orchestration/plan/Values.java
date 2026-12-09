package com.enterprise.orchestration.plan;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/** Value semantics shared by every plan runtime (docs/workflow-execution-contract.md, "Values"). */
public final class Values {
    private Values() {}

    public static BigDecimal toDecimal(Number n) {
        if (n instanceof BigDecimal d) return d;
        if (n instanceof BigInteger b) return new BigDecimal(b);
        if (n instanceof Double || n instanceof Float) return new BigDecimal(n.toString());
        return BigDecimal.valueOf(n.longValue());
    }

    /** Only {@code true} is true; {@code false} and null are false; any other value is a plan error. */
    public static boolean truthy(Object v, String where) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        throw new PlanError(where + ": expected a boolean but found " + describe(v));
    }

    /** null equals only null; numbers compare by value (90.0 equals 90.00); strings, booleans, objects and arrays compare structurally. */
    public static boolean valueEquals(Object a, Object b) {
        if (a == null || b == null) return a == null && b == null;
        if (a instanceof Number x && b instanceof Number y) return toDecimal(x).compareTo(toDecimal(y)) == 0;
        if (a instanceof CharSequence x && b instanceof CharSequence y) return x.toString().equals(y.toString());
        if (a instanceof Boolean x && b instanceof Boolean y) return x.equals(y);
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            if (x.size() != y.size()) return false;
            for (var e : x.entrySet()) if (!y.containsKey(e.getKey()) || !valueEquals(e.getValue(), y.get(e.getKey()))) return false;
            return true;
        }
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) if (!valueEquals(x.get(i), y.get(i))) return false;
            return true;
        }
        return false;
    }

    /** Blank = null or only ASCII whitespace (space, tab, CR, LF). Any other non-string is a plan error. */
    public static boolean blank(Object v) {
        if (v == null) return true;
        if (!(v instanceof CharSequence s)) throw new PlanError("blank(): expected a string but found " + describe(v));
        for (int i = 0; i < s.length(); i++) if (" \t\r\n".indexOf(s.charAt(i)) < 0) return false;
        return true;
    }

    public static String describe(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean) return "a boolean";
        if (v instanceof Number) return "a number";
        if (v instanceof CharSequence) return "a string";
        if (v instanceof List) return "an array";
        return "an object";
    }
}
