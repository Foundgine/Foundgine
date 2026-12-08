package com.enterprise.orchestration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure and deterministic (no I/O, clock or randomness), so it is safe inside workflow code: validates a plan, orders it
 * into waves that may run in parallel, and substitutes bindings. Substitution is whole-value only, never string
 * interpolation, so a bound value can never change the structure of an intent.
 */
public final class IntentStitcher {
    private IntentStitcher() {}

    public static final int MAX_FRAGMENTS = 8;
    public static final String INPUT = "in";
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");

    public static final class StitchException extends RuntimeException {
        public StitchException(String message) { super(message); }
    }

    /** Validates the plan and returns its fragments grouped into dependency waves, each wave in plan order. */
    public static List<List<OpenIntent.Fragment>> waves(OpenIntent.Plan plan, Set<String> allowedDomains) {
        if (plan == null || plan.fragments() == null || plan.fragments().isEmpty())
            throw new StitchException("The plan has no fragments.");
        if (plan.fragments().size() > MAX_FRAGMENTS)
            throw new StitchException("The plan has more than " + MAX_FRAGMENTS + " fragments.");

        Map<String, OpenIntent.Fragment> byId = new LinkedHashMap<>();
        for (var f : plan.fragments()) {
            if (f == null || f.id() == null || !ID.matcher(f.id()).matches())
                throw new StitchException("Invalid fragment id.");
            if (INPUT.equals(f.id())) throw new StitchException("Fragment id '" + INPUT + "' is reserved.");
            if (byId.put(f.id(), f) != null) throw new StitchException("Duplicate fragment id '" + f.id() + "'.");
            if (f.domain() == null || !allowedDomains.contains(f.domain()))
                throw new StitchException("Fragment '" + f.id() + "' names an unregistered domain.");
            if (f.intent() == null || f.intent().isEmpty())
                throw new StitchException("Fragment '" + f.id() + "' has no intent.");
        }
        for (var f : plan.fragments()) {
            var after = after(f);
            for (var dep : after) {
                if (dep.equals(f.id())) throw new StitchException("Fragment '" + f.id() + "' depends on itself.");
                if (!byId.containsKey(dep))
                    throw new StitchException("Fragment '" + f.id() + "' depends on unknown fragment '" + dep + "'.");
            }
            for (var ref : references(f.intent())) {
                var head = head(ref);
                if (!INPUT.equals(head) && !after.contains(head))
                    throw new StitchException("Fragment '" + f.id() + "' binds to '" + head + "' without listing it in 'after'.");
            }
        }

        List<List<OpenIntent.Fragment>> waves = new ArrayList<>();
        Set<String> done = new LinkedHashSet<>();
        var remaining = new ArrayList<>(plan.fragments());
        while (!remaining.isEmpty()) {
            var wave = new ArrayList<OpenIntent.Fragment>();
            for (var f : remaining) if (done.containsAll(after(f))) wave.add(f);
            if (wave.isEmpty()) throw new StitchException("The plan has a dependency cycle.");
            wave.forEach(f -> done.add(f.id()));
            remaining.removeAll(wave);
            waves.add(wave);
        }
        return waves;
    }

    /** Returns a copy of the intent with every whole-value binding replaced from the scope ({@code in} and finished fragments). */
    public static Map<String, Object> bind(Map<String, Object> intent, Map<String, Object> scope) {
        @SuppressWarnings("unchecked")
        var bound = (Map<String, Object>) bindNode(intent, scope);
        return bound;
    }

    private static Object bindNode(Object node, Map<String, Object> scope) {
        if (node instanceof String s) {
            if (s.startsWith("$$")) return s.substring(1);
            return s.startsWith("$") ? resolve(s.substring(1), scope) : s;
        }
        if (node instanceof Map<?, ?> m) {
            // Explicit, data-only fan-out binding: {$map:{from:"fragment.rows",field:"Key"}} becomes
            // a scalar list suitable for the domain reader's existing IN grammar. No expression evaluation.
            if (m.size() == 1 && (m.containsKey("$map") || m.containsKey("$single"))) {
                boolean single = m.containsKey("$single");
                Object rawSpec = m.get(single ? "$single" : "$map");
                if (!(rawSpec instanceof Map<?, ?> spec) || spec.size() != 2
                        || !(spec.get("from") instanceof String from) || !(spec.get("field") instanceof String field))
                    throw new StitchException((single ? "$single" : "$map") + " must be {from:<path>,field:<field>}.");
                Object rows = resolve(from, scope);
                if (!(rows instanceof List<?> list)) throw new StitchException("binding source '$" + from + "' is not a list.");
                if (single) {
                    if (list.size() != 1) throw new StitchException("Expected exactly one row at '$" + from + "' but found " + list.size() + "; customer resolution is ambiguous or missing.");
                    if (!(list.get(0) instanceof Map<?, ?> item) || !item.containsKey(field))
                        throw new StitchException("$single source row has no field '" + field + "'.");
                    return item.get(field);
                }
                var values = new ArrayList<Object>(list.size());
                for (var row : list) {
                    if (!(row instanceof Map<?, ?> item) || !item.containsKey(field))
                        throw new StitchException("$map source row has no field '" + field + "'.");
                    if (item.get(field) != null) values.add(item.get(field)); // a null key matches nothing
                }
                // Preserve the downstream IN grammar while guaranteeing no match for an empty upstream set.
                if (values.isEmpty()) values.add("__foundgine_empty_result__");
                return values;
            }
            var copy = new LinkedHashMap<String, Object>();
            m.forEach((k, v) -> copy.put(String.valueOf(k), bindNode(v, scope))); // keys are never bound
            return copy;
        }
        if (node instanceof List<?> l) {
            var copy = new ArrayList<Object>(l.size());
            for (var v : l) copy.add(bindNode(v, scope));
            return copy;
        }
        return node;
    }

    /** True when a {@code $map} in the intent has no key to filter by, so the fragment can only return nothing. */
    public static boolean hasEmptyFanOut(Object node, Map<String, Object> scope) {
        if (node instanceof Map<?, ?> m) {
            if (m.size() == 1 && m.get("$map") instanceof Map<?, ?> spec && spec.get("from") instanceof String from
                    && spec.get("field") instanceof String field)
                return resolve(from, scope) instanceof List<?> rows
                        && rows.stream().allMatch(r -> r instanceof Map<?, ?> row && row.containsKey(field) && row.get(field) == null);
            return m.values().stream().anyMatch(v -> hasEmptyFanOut(v, scope));
        }
        return false;
    }

    private static Object resolve(String path, Map<String, Object> scope) {
        var parts = path.split("\\.", -1);
        if (!scope.containsKey(parts[0]))
            throw new StitchException("Binding '$" + path + "' refers to '" + parts[0] + "', which has no result.");
        Object current = scope.get(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            var part = parts[i];
            if (current instanceof Map<?, ?> m) {
                if (!m.containsKey(part)) throw new StitchException("Binding '$" + path + "': no '" + part + "'.");
                current = m.get(part);
            } else if (current instanceof List<?> l) {
                int idx;
                try { idx = Integer.parseInt(part); }
                catch (NumberFormatException e) { throw new StitchException("Binding '$" + path + "': '" + part + "' is not an index."); }
                if (idx < 0 || idx >= l.size()) throw new StitchException("Binding '$" + path + "': index " + idx + " is out of range.");
                current = l.get(idx);
            } else {
                throw new StitchException("Binding '$" + path + "': cannot read '" + part + "' from a scalar.");
            }
        }
        return current;
    }

    /** All binding paths (without the leading $) found in the intent's values. */
    static List<String> references(Object node) {
        var out = new ArrayList<String>();
        collect(node, out);
        return out;
    }

    private static void collect(Object node, List<String> out) {
        if (node instanceof String s) {
            if (s.startsWith("$") && !s.startsWith("$$")) out.add(s.substring(1));
        } else if (node instanceof Map<?, ?> m) {
            if (m.size() == 1 && (m.get("$map") instanceof Map<?, ?> || m.get("$single") instanceof Map<?, ?>)) {
                Object specValue = m.containsKey("$map") ? m.get("$map") : m.get("$single");
                if (specValue instanceof Map<?, ?> spec && spec.get("from") instanceof String from) out.add(from);
            }
            else m.values().forEach(v -> collect(v, out));
        } else if (node instanceof List<?> l) {
            l.forEach(v -> collect(v, out));
        }
    }

    private static String head(String path) {
        int dot = path.indexOf('.');
        return dot < 0 ? path : path.substring(0, dot);
    }

    private static List<String> after(OpenIntent.Fragment f) {
        return f.after() == null ? List.of() : f.after();
    }
}
