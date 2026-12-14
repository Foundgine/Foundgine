package com.foundgine.workflow;

import java.math.BigDecimal;
import java.util.*;

/** Typed reads of a parsed JSON object; every shape problem is a StitchingException with the same text JsonShape.cs gives. */
final class Shape {
    private Shape() {}

    static String str(Map<String, Object> m, String name) {
        if (m.get(name) instanceof String s) return s;
        throw new StitchingException("Missing string '" + name + "'.");
    }

    static String nullableStr(Map<String, Object> m, String name) {
        var v = m.get(name);
        if (v == null) return null;
        if (v instanceof String s) return s;
        throw new StitchingException("Missing string '" + name + "'.");
    }

    static boolean bool(Map<String, Object> m, String name) {
        if (m.get(name) instanceof Boolean b) return b;
        throw new StitchingException("Missing boolean '" + name + "'.");
    }

    static int integer(Map<String, Object> m, String name) {
        if (m.get(name) instanceof BigDecimal d) {
            try { return d.intValueExact(); } catch (ArithmeticException e) { /* falls through */ }
        }
        throw new StitchingException("Missing integer '" + name + "'.");
    }

    static List<?> list(Map<String, Object> m, String name) {
        if (m.get(name) instanceof List<?> l) return l;
        throw new StitchingException("Missing list '" + name + "'.");
    }

    static List<?> optional(Map<String, Object> m, String name) {
        var v = m.get(name);
        if (v == null) return List.of();
        if (v instanceof List<?> l) return l;
        throw new StitchingException("Missing list '" + name + "'.");
    }

    static List<String> strings(Map<String, Object> m, String name, boolean required) {
        var out = new ArrayList<String>();
        for (var x : required ? list(m, name) : optional(m, name))
            if (x instanceof String s) out.add(s); else throw new StitchingException("List '" + name + "' holds a non-string.");
        return out;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object o, String what) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new StitchingException(what + " is not an object.");
    }
}
