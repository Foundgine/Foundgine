package com.enterprise.orchestration;

import com.enterprise.orchestration.semantic.ComposedVocabulary;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns inbound per-domain read intents into an {@link OpenIntent.Plan} using only the composed vocabulary. Pure.
 * The items must form one tree over the declared links: exactly one item without a parent, and exactly one way to reach
 * every other. Nothing is guessed or added: a missing or ambiguous path is rejected. Composing is not authorizing;
 * each domain still authorizes its own fragment.
 */
public final class IntentComposer {
    static final int MAX_SELECT = 20, MAX_WHERE = 10, DEFAULT_TAKE = 100, MAX_TAKE = 200;
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");

    public static final class ComposeException extends RuntimeException {
        public ComposeException(String message) { super(message); }
    }

    private record Edge(InboundIntent.Item parent, ComposedVocabulary.Link link) {}

    private final ComposedVocabulary vocabulary;

    public IntentComposer(ComposedVocabulary vocabulary) { this.vocabulary = vocabulary; }

    public OpenIntent.Plan compose(InboundIntent.Request request) {
        if (request == null || request.schemaVersion() != 1) throw new ComposeException("Unsupported request version.");
        if (request.tenantId() == null || request.tenantId().isBlank())
            throw new ComposeException("Authenticated tenant context is required.");
        var items = request.intents();
        if (items == null || items.isEmpty() || items.size() > ComposedVocabulary.MAX_FRAGMENTS)
            throw new ComposeException("Send 1 to " + ComposedVocabulary.MAX_FRAGMENTS + " intents.");
        var ids = new LinkedHashSet<String>();
        for (var item : items) {
            validate(item);
            if (!ids.add(item.id())) throw new ComposeException("Duplicate intent id '" + item.id() + "'.");
        }

        var parents = new LinkedHashMap<String, Edge>();
        var roots = new ArrayList<InboundIntent.Item>();
        for (var child : items) {
            var edges = new ArrayList<Edge>();
            for (var link : vocabulary.links()) {
                if (!is(link.to(), child)) continue;
                for (var parent : items)
                    if (parent != child && is(link.from(), parent)) edges.add(new Edge(parent, link));
            }
            if (edges.size() > 1)
                throw new ComposeException("'" + child.id() + "' can be reached in more than one way: "
                        + edges.stream().map(e -> e.parent().id() + " via " + e.link().name())
                                .collect(Collectors.joining(", ")) + ".");
            if (edges.isEmpty()) roots.add(child);
            else parents.put(child.id(), edges.get(0));
        }
        if (roots.size() > 1) throw new ComposeException(noPath(items, roots));

        var hasChildren = parents.values().stream().map(e -> e.parent().id()).collect(Collectors.toSet());
        var fragments = new ArrayList<OpenIntent.Fragment>();
        for (var item : items) {
            boolean parentOfOthers = hasChildren.contains(item.id());
            int take = item.take() != null ? item.take()
                    : parentOfOthers ? ComposedVocabulary.MAX_LIST_VALUES : DEFAULT_TAKE;
            if (parentOfOthers && take > ComposedVocabulary.MAX_LIST_VALUES)
                throw new ComposeException("'" + item.id() + "' feeds other intents, so take is at most "
                        + ComposedVocabulary.MAX_LIST_VALUES + ".");

            var where = new LinkedHashMap<String, Object>();
            if (item.where() != null) item.where().forEach((field, value) -> where.put(field, literal(value)));
            var edge = parents.get(item.id());
            if (edge != null) {
                var field = edge.link().to().field();
                if (where.containsKey(field))
                    throw new ComposeException("'" + item.id() + "' cannot filter on " + field + "; link "
                            + edge.link().name() + " sets it.");
                // Always the whole parent set: no row is picked on the caller's behalf.
                where.put(field, Map.of("$map",
                        Map.of("from", edge.parent().id() + ".rows", "field", edge.link().from().field())));
            }
            if (where.size() > MAX_WHERE) throw new ComposeException("'" + item.id() + "' has too many filters.");

            // A parent must return the fields its children bind to.
            var select = new LinkedHashSet<>(item.select());
            parents.values().stream().filter(e -> e.parent().id().equals(item.id()))
                    .forEach(e -> select.add(e.link().from().field()));
            if (select.size() > MAX_SELECT) throw new ComposeException("'" + item.id() + "' selects too many fields.");

            var intent = new LinkedHashMap<String, Object>();
            intent.put("read", item.entity());
            intent.put("select", List.copyOf(select));
            intent.put("where", where);
            intent.put("take", take);
            fragments.add(new OpenIntent.Fragment(item.id(), item.domain(),
                    edge == null ? List.of() : List.of(edge.parent().id()), intent));
        }
        var plan = new OpenIntent.Plan(1, request.tenantId(), request.correlationId(), Map.of(), List.copyOf(fragments));
        try {
            IntentStitcher.waves(plan, vocabulary.domainQueues().keySet());
        } catch (IntentStitcher.StitchException e) {
            throw new ComposeException(e.getMessage()); // a cycle among the links
        }
        return plan;
    }

    private void validate(InboundIntent.Item item) {
        if (item == null || item.id() == null || !ID.matcher(item.id()).matches() || IntentStitcher.INPUT.equals(item.id()))
            throw new ComposeException("Invalid intent id.");
        var what = "'" + item.id() + "'";
        if (item.domain() == null || !vocabulary.domainQueues().containsKey(item.domain()))
            throw new ComposeException(what + " names an unregistered domain.");
        if (!vocabulary.hasEntity(item.domain(), item.entity())
                || !vocabulary.entity(item.domain(), item.entity()).readable())
            throw new ComposeException(what + ": " + item.domain() + "." + item.entity() + " is not a readable entity.");
        var entity = vocabulary.entity(item.domain(), item.entity());
        if (item.select() == null || item.select().isEmpty())
            throw new ComposeException(what + " selects nothing.");
        for (var field : item.select())
            if (!entity.fields().contains(field)) throw new ComposeException(what + ": unknown field " + field + ".");
        if (item.take() != null && (item.take() < 1 || item.take() > MAX_TAKE))
            throw new ComposeException(what + ": take must be 1 to " + MAX_TAKE + ".");
        if (item.where() == null) return;
        item.where().forEach((field, value) -> {
            if (!entity.fields().contains(field)) throw new ComposeException(what + ": unknown field " + field + ".");
            if (field.equals(vocabulary.tenantField(item.domain())))
                throw new ComposeException(what + ": the tenant cannot be filtered.");
            var values = value instanceof List<?> list ? list : java.util.Collections.singletonList(value);
            if (values.isEmpty() || values.size() > ComposedVocabulary.MAX_LIST_VALUES)
                throw new ComposeException(what + ": a filter list holds 1 to " + ComposedVocabulary.MAX_LIST_VALUES + " values.");
            var allowed = entity.values().get(field);
            for (var v : values) {
                if (!(v instanceof String || v instanceof Number || v instanceof Boolean))
                    throw new ComposeException(what + ": filter values must be scalars.");
                if (allowed != null && !allowed.contains(String.valueOf(v)))
                    throw new ComposeException(what + ": " + field + " must be one of " + allowed + ".");
            }
        });
    }

    /** Caller text is data: a leading '$' is escaped so the stitcher never reads it as a binding. */
    private static Object literal(Object value) {
        if (value instanceof List<?> list) return list.stream().map(IntentComposer::literal).toList();
        return value instanceof String s && s.startsWith("$") ? "$" + s : value;
    }

    private static boolean is(ComposedVocabulary.Ref ref, InboundIntent.Item item) {
        return ref.domain().equals(item.domain()) && ref.entity().equals(item.entity());
    }

    /** Names the entities that would connect the items, if the links declare a route. The caller decides to add them. */
    private String noPath(List<InboundIntent.Item> items, List<InboundIntent.Item> roots) {
        var present = items.stream().map(i -> i.domain() + "." + i.entity()).collect(Collectors.toSet());
        for (var orphan : roots) {
            var start = orphan.domain() + "." + orphan.entity();
            var queue = new ArrayDeque<List<String>>();
            queue.add(List.of(start));
            var visited = new LinkedHashSet<String>();
            while (!queue.isEmpty()) {
                var path = queue.removeFirst();
                var at = path.get(path.size() - 1);
                for (var link : vocabulary.links()) {
                    var to = link.to().domain() + "." + link.to().entity();
                    var from = link.from().domain() + "." + link.from().entity();
                    if (!to.equals(at) || !visited.add(from)) continue;
                    if (present.contains(from)) {
                        var missing = new ArrayList<>(path.subList(1, path.size()));
                        java.util.Collections.reverse(missing);
                        if (!missing.isEmpty())
                            return "No direct link reaches '" + orphan.id() + "'. Also request: " + String.join(", ", missing) + ".";
                    }
                    var next = new ArrayList<>(path);
                    next.add(from);
                    queue.add(next);
                }
            }
        }
        return "No declared link connects: " + roots.stream().map(InboundIntent.Item::id).collect(Collectors.joining(", ")) + ".";
    }
}
