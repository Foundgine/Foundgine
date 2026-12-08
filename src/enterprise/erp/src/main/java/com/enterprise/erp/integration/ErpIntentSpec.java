package com.enterprise.erp.integration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The accepted grammar of an open-intent read fragment, and nothing else. Pure (no Foundgine, JPA or Spring), so it can be
 * tested without a database. Grammar: {@code read} (entity name), {@code select} (1..20 field names), optional
 * {@code where} (field to scalar, or to a list of scalars for IN), optional {@code orderBy} (list of
 * {@code {field, direction}}), optional {@code take} (1..200, default 100). Anything else is rejected.
 */
public record ErpIntentSpec(String entity, List<String> select, Map<String, Object> where, List<Order> orderBy, int take) {
    static final int MAX_SELECT = 20, MAX_WHERE = 10, MAX_IN = 50, MAX_ORDER = 3, DEFAULT_TAKE = 100, MAX_TAKE = 200;
    private static final Set<String> KEYS = Set.of("read", "select", "where", "orderBy", "take");
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,63}");

    public record Order(String field, boolean descending) {}

    /** A fragment this ERP will not run; the activity reports it as a non-retryable IntentRejected. */
    public static final class IntentRejectedException extends RuntimeException {
        public IntentRejectedException(String message) { super(message); }
    }

    public static ErpIntentSpec parse(Map<String, Object> intent) {
        if (intent == null) throw new IntentRejectedException("The fragment has no intent.");
        for (var key : intent.keySet())
            if (!KEYS.contains(key)) throw new IntentRejectedException("Unsupported intent key '" + key + "'.");

        var entity = name(intent.get("read"), "read");

        if (!(intent.get("select") instanceof List<?> select) || select.isEmpty() || select.size() > MAX_SELECT)
            throw new IntentRejectedException("select must list 1 to " + MAX_SELECT + " fields.");
        var fields = new ArrayList<String>();
        for (var f : select) fields.add(name(f, "select"));

        var where = new LinkedHashMap<String, Object>();
        if (intent.get("where") != null) {
            if (!(intent.get("where") instanceof Map<?, ?> w) || w.size() > MAX_WHERE)
                throw new IntentRejectedException("where must be an object with at most " + MAX_WHERE + " fields.");
            for (var e : w.entrySet()) {
                var field = name(e.getKey(), "where");
                if (e.getValue() instanceof List<?> list) {
                    if (list.isEmpty() || list.size() > MAX_IN)
                        throw new IntentRejectedException("A where list must hold 1 to " + MAX_IN + " values.");
                    list.forEach(ErpIntentSpec::scalar);
                } else {
                    scalar(e.getValue());
                }
                where.put(field, e.getValue());
            }
        }

        var order = new ArrayList<Order>();
        if (intent.get("orderBy") != null) {
            if (!(intent.get("orderBy") instanceof List<?> list) || list.size() > MAX_ORDER)
                throw new IntentRejectedException("orderBy must be a list of at most " + MAX_ORDER + " terms.");
            for (var item : list) {
                if (!(item instanceof Map<?, ?> m) || !Set.of("field", "direction").containsAll(m.keySet()))
                    throw new IntentRejectedException("Each orderBy term is {field, direction}.");
                var dir = String.valueOf(m.get("direction") == null ? "asc" : m.get("direction")).toLowerCase();
                if (!dir.equals("asc") && !dir.equals("desc"))
                    throw new IntentRejectedException("direction must be asc or desc.");
                order.add(new Order(name(m.get("field"), "orderBy"), dir.equals("desc")));
            }
        }

        int take = DEFAULT_TAKE;
        if (intent.get("take") != null) {
            if (!(intent.get("take") instanceof Number n) || n.doubleValue() != n.intValue()
                    || n.intValue() < 1 || n.intValue() > MAX_TAKE)
                throw new IntentRejectedException("take must be an integer from 1 to " + MAX_TAKE + ".");
            take = n.intValue();
        }
        return new ErpIntentSpec(entity, List.copyOf(fields), where, List.copyOf(order), take);
    }

    private static String name(Object value, String where) {
        if (!(value instanceof String s) || !NAME.matcher(s).matches())
            throw new IntentRejectedException("Invalid name in " + where + ".");
        return s;
    }

    private static void scalar(Object v) {
        if (!(v instanceof String || v instanceof Number || v instanceof Boolean))
            throw new IntentRejectedException("where values must be strings, numbers or booleans.");
    }
}
