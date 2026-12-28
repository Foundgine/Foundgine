package com.foundgine.federation.mutation;

import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.federation.sync.Values;
import com.foundgine.workflow.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns a request into ordered, fully bound steps. The request is a declared mutation ({@code mutation} or a phrase in
 * {@code intent}, plus {@code input}) or an open intent: {@code intent} is an object whose {@code operations} the caller composes.
 * Everything is checked before the first write: grounding, the caller's write claims, and the shape and types of every row.
 * It never writes.
 */
public final class MutationPlanner {
    private MutationPlanner() {}

    private static final Pattern WORD = Pattern.compile("[a-z0-9]+");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    /** {@code status}: PLANNED, UNSUPPORTED, DENIED or INVALID. */
    public record Prepared(String status, String message, String mutation, String mutationId, String fingerprint, List<Step> steps) {
        public boolean planned() { return status.equals("PLANNED"); }
    }

    private static final class Invalid extends RuntimeException {
        Invalid(String message) { super(message); }
    }

    private static Prepared refused(String status, String message) { return new Prepared(status, message, null, null, null, List.of()); }

    public static Prepared prepare(MutationPlan plan, Map<String, Object> request, Set<String> claims) {
        try {
            var unknown = request.keySet().stream().filter(k -> !Set.of("mutationId", "mutation", "intent", "input").contains(k)).sorted().toList();
            if (!unknown.isEmpty()) throw new Invalid("unknown request fields " + unknown);
            if (request.get("intent") instanceof Map<?, ?>) return open(plan, request, claims);
            var named = text(request, "mutation");
            var intent = text(request, "intent");
            if (named == null && intent == null) throw new Invalid("give 'mutation' or 'intent'");

            Map<String, Object> mutation = null;
            var grounded = intent == null ? null : normalize(plan, intent);
            for (var m : SyncPlan.objects(plan.data().get("mutations"))) {
                if (named != null && !named.equals(m.get("name"))) continue;
                if (grounded != null && !SyncPlan.strings(m.get("phrases")).contains(grounded)) continue;
                mutation = m;
            }
            if (mutation == null) return refused("UNSUPPORTED", "No declared mutation matches the request.");
            if (!claims.containsAll(SyncPlan.strings(mutation.get("claims"))))
                return refused("DENIED", "The caller needs " + SyncPlan.strings(mutation.get("claims")) + ".");

            var id = text(request, "mutationId");
            if (id == null || !ID.matcher(id).matches()) throw new Invalid("'mutationId' is required: 1-64 characters of A-Z a-z 0-9 . _ -");
            var steps = steps(mutation, object(request.get("input"), "input"));
            var name = SyncPlan.str(mutation, "name");
            return new Prepared("PLANNED", "", name, id, fingerprint(name, steps), steps);
        } catch (Invalid e) {
            return refused("INVALID", e.getMessage());
        }
    }

    private static final Pattern ALIAS = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    /**
     * {@code {"operations":[{"kind":"create","entity":"Customer","as":"c","fields":{...}}]}}. A field is a literal or
     * {@code {"from":"alias.Property"}} of an earlier operation. Operations run in the order given.
     */
    private static Prepared open(MutationPlan plan, Map<String, Object> request, Set<String> claims) {
        if (request.get("mutation") != null || request.get("input") != null)
            throw new Invalid("an open intent takes neither 'mutation' nor 'input'");
        var surface = SyncPlan.map(plan.data().get("open"));
        var entities = SyncPlan.objects(surface.get("entities"));
        var intent = object(request.get("intent"), "intent");
        if (!intent.keySet().equals(Set.of("operations")) || !(intent.get("operations") instanceof List<?> list) || list.isEmpty())
            throw new Invalid("intent must be {\"operations\": [at least one]}");
        if (list.size() > ((Number) surface.get("maxOperations")).intValue()) throw new Invalid("too many operations");

        var operations = new ArrayList<Map<String, Object>>();
        var targets = new ArrayList<Map<String, Object>>();
        var needed = new java.util.TreeSet<String>();
        for (var item : list) {
            var operation = object(item, "operation");
            if (!Set.of("kind", "entity", "as", "fields").containsAll(operation.keySet()))
                throw new Invalid("an operation takes only 'kind', 'entity', 'as' and 'fields'");
            var kind = text(operation, "kind");
            if (!"create".equals(kind)) return refused("UNSUPPORTED", "Only 'create' operations are supported.");
            var entity = text(operation, "entity");
            var target = entities.stream().filter(e -> e.get("modelName").equals(entity)).findFirst().orElse(null);
            if (target == null) return refused("UNSUPPORTED", "Entity '" + entity + "' is not open to writes.");
            operations.add(operation);
            targets.add(target);
            needed.add(SyncPlan.str(target, "claim"));
        }
        if (!claims.containsAll(needed)) return refused("DENIED", "The caller needs " + List.copyOf(needed) + ".");

        var id = text(request, "mutationId");
        if (id == null || !ID.matcher(id).matches()) throw new Invalid("'mutationId' is required: 1-64 characters of A-Z a-z 0-9 . _ -");

        var bound = new LinkedHashMap<String, Map<String, Object>>();
        var types = new LinkedHashMap<String, String>();
        var keys = new HashSet<List<Object>>();
        var ids = new HashSet<String>();
        var steps = new ArrayList<Step>();
        for (int i = 0; i < operations.size(); i++) {
            var operation = operations.get(i);
            var target = targets.get(i);
            var alias = text(operation, "as");
            if (alias != null && !ALIAS.matcher(alias).matches()) throw new Invalid("'as' must be a name of letters, digits and _");
            var stepId = alias == null ? "op" + i + "." : alias; // the dot keeps generated ids apart from aliases
            if (!ids.add(stepId)) throw new Invalid("alias '" + alias + "' is used twice");

            var properties = new LinkedHashMap<String, String>();
            for (var c : SyncPlan.objects(target.get("columns"))) properties.put(SyncPlan.str(c, "property"), SyncPlan.str(c, "type"));
            var literals = new LinkedHashMap<String, Object>();
            var bind = new LinkedHashMap<String, Object>();
            for (var field : object(operation.get("fields"), stepId + ".fields").entrySet()) {
                var property = field.getKey();
                if (!properties.containsKey(property)) throw new Invalid(stepId + ": unknown property '" + property + "'");
                if (!(field.getValue() instanceof Map<?, ?> reference)) {
                    literals.put(property, field.getValue());
                    continue;
                }
                if (!reference.keySet().equals(Set.of("from")) || !(reference.get("from") instanceof String from))
                    throw new Invalid(stepId + "." + property + " must be a scalar or {\"from\": \"alias.Property\"}");
                var type = types.get(from);
                if (type == null) throw new Invalid(stepId + "." + property + ": '" + from + "' is not a property of an earlier alias");
                if (!type.equals(properties.get(property))) throw new Invalid(stepId + "." + property + ": '" + from + "' is not a " + properties.get(property));
                var parts = from.split("\\.", 2);
                bind.put(property, Map.of("node", parts[0], "property", parts[1]));
            }
            var row = row(Map.of("columns", target.get("columns"), "bind", bind), literals, bound, stepId);
            var key = new ArrayList<Object>();
            key.add(target.get("model"));
            SyncPlan.strings(target.get("key")).forEach(k -> key.add(row.get(k)));
            if (!keys.add(key)) throw new Invalid(stepId + " repeats a key");
            if (alias != null) {
                bound.put(alias, row);
                properties.forEach((property, type) -> types.put(alias + "." + property, type));
            }
            steps.add(new Step(stepId, SyncPlan.str(target, "service"), SyncPlan.str(target, "model"), row));
        }
        return new Prepared("PLANNED", "", "OpenIntent", id, fingerprint("OpenIntent", steps), List.copyOf(steps));
    }

    /** Lowercase words without the filler words; a phrase matches only the whole of it, so negations never ground. */
    static String normalize(MutationPlan plan, String intent) {
        if (intent.length() > 2000) throw new Invalid("intent must be at most 2000 characters");
        var filler = Set.copyOf(SyncPlan.strings(plan.data().get("fillerWords")));
        var words = new ArrayList<String>();
        var m = WORD.matcher(intent.toLowerCase(Locale.ROOT));
        while (m.find()) if (!filler.contains(m.group())) words.add(m.group());
        // A character outside a-z0-9 and punctuation would be dropped silently and could hide words such as a negation.
        if (intent.codePoints().anyMatch(c -> c > 127 && Character.isLetterOrDigit(c))) return "";
        return String.join(" ", words);
    }

    private static List<Step> steps(Map<String, Object> mutation, Map<String, Object> input) {
        var nodes = SyncPlan.objects(mutation.get("nodes"));
        var names = nodes.stream().map(n -> SyncPlan.str(n, "name")).collect(Collectors.toSet());
        var unknown = input.keySet().stream().filter(k -> !names.contains(k)).sorted().toList();
        if (!unknown.isEmpty()) throw new Invalid("unknown input " + unknown);

        var bound = new LinkedHashMap<String, Map<String, Object>>();
        var steps = new ArrayList<Step>();
        for (var node : nodes) {
            var name = SyncPlan.str(node, "name");
            var many = SyncPlan.bool(node, "many");
            var given = input.get(name);
            if (given == null && SyncPlan.bool(node, "optional")) continue;
            var items = new ArrayList<Map<String, Object>>();
            if (many) {
                if (!(given instanceof List<?> list) || list.isEmpty()) throw new Invalid(name + " must be a non-empty array");
                if (list.size() > ((Number) node.get("maxItems")).intValue()) throw new Invalid(name + " has too many items");
                for (var item : list) items.add(object(item, name + " item"));
            } else {
                // A node whose required properties are all bound may be left out of the input.
                items.add(given == null ? Map.of() : object(given, name));
            }
            var keys = new HashSet<List<Object>>();
            for (int i = 0; i < items.size(); i++) {
                var id = many ? name + "[" + i + "]" : name;
                var row = row(node, items.get(i), bound, id);
                if (!keys.add(SyncPlan.strings(node.get("key")).stream().map(row::get).toList())) throw new Invalid(id + " repeats a key");
                if (!many) bound.put(name, row);
                steps.add(new Step(id, SyncPlan.str(node, "service"), SyncPlan.str(node, "model"), row));
            }
        }
        return List.copyOf(steps);
    }

    private static Map<String, Object> row(Map<String, Object> node, Map<String, Object> item, Map<String, Map<String, Object>> bound, String id) {
        var bind = SyncPlan.map(node.get("bind"));
        var columns = SyncPlan.objects(node.get("columns"));
        var properties = columns.stream().map(c -> SyncPlan.str(c, "property")).collect(Collectors.toSet());
        for (var key : item.keySet()) {
            if (!properties.contains(key)) throw new Invalid(id + ": unknown property '" + key + "'");
            if (bind.containsKey(key)) throw new Invalid(id + ": '" + key + "' is set by the mutation and must not be sent");
        }
        var row = new LinkedHashMap<String, Object>();
        for (var column : columns) {
            var property = SyncPlan.str(column, "property");
            var source = SyncPlan.map(bind.get(property));
            Object value = source == null ? item.get(property)
                    : bound.get(SyncPlan.str(source, "node")).get(SyncPlan.str(source, "property"));
            var type = SyncPlan.str(column, "type");
            if (value != null) {
                if (value instanceof Map || value instanceof List) throw new Invalid(id + "." + property + " must be a scalar");
                if (type.equals("string") && !(value instanceof String)) throw new Invalid(id + "." + property + " must be a string");
                try { value = Values.normalize(column, value); }
                catch (RuntimeException e) { throw new Invalid(id + "." + property + " is not a valid " + type); }
            }
            if (SyncPlan.bool(column, "required") && (value == null || "".equals(value))) throw new Invalid(id + "." + property + " is required");
            row.put(property, value);
        }
        return row;
    }

    private static String text(Map<String, Object> request, String key) {
        var value = request.get(key);
        if (value == null) return null;
        if (value instanceof String s && !s.isBlank()) return s;
        throw new Invalid("'" + key + "' must be a non-empty string");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String what) {
        if (value instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new Invalid(what + " must be an object");
    }

    private static String fingerprint(String mutation, List<Step> steps) {
        var text = mutation + Json.canonical(steps.stream().map(s -> Map.of("id", s.id(), "model", s.model(), "data", s.data())).toList());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
