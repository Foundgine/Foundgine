package com.enterprise.orchestration;

import com.enterprise.orchestration.semantic.ComposedVocabulary;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic L0-L8 grounder. Every lexical term, entity, field, link, filter value and the plan shape come from the
 * composed domain vocabulary ({@link ComposedVocabulary}); nothing semantic is declared in this class. It proposes
 * meaning; each domain still authorizes its own read.
 */
public final class LexicalGrounder {
    public enum Status { GROUNDED, NEEDS_CLARIFICATION, UNSUPPORTED }
    public record Candidate(String entity, String domain, String attribute) {}
    public record Trace(String level, String input, String output, String explanation) {}
    public record Grounding(Status status, String normalized, String concept, String customerName,
                            List<Candidate> candidates, List<Trace> trace, OpenIntent.Plan plan, String message) {}

    /** Plan input key naming the CRM field a selected candidate id binds to. Replay-safe: it travels in the recorded plan. */
    public static final String SELECTION_FIELD = "customerSelectionField";
    /** Words that end a customer name but are not domain vocabulary. */
    private static final List<String> FUNCTION_WORDS = List.of("with", "and", "their", "its", "open", "all", "the", "me", "my");

    private final ComposedVocabulary vocabulary;
    private final Pattern customerPattern;
    private final List<String> stopTerms;

    public LexicalGrounder(ComposedVocabulary vocabulary) {
        this.vocabulary = Objects.requireNonNull(vocabulary);
        if (vocabulary.concepts().isEmpty()) throw new IllegalStateException("The composition declares no concept.");
        var terms = new LinkedHashSet<String>(FUNCTION_WORDS);
        for (var concept : vocabulary.concepts()) {
            // Candidate lookup and clarification (GroundedIntentWorkflow) only know how to select a CRM customer.
            if (!concept.subject().domain().equals("crm") || !concept.subject().entity().equals("Customer"))
                throw new IllegalStateException("Concept " + concept.name() + ": grounded intent only supports a crm.Customer subject.");
            for (var f : concept.fragments())
                terms.addAll(ComposedVocabulary.entityTerms(vocabulary.entity(f.domain(), f.entity())));
            for (var a : concept.anchors()) a.orFields().forEach(f -> terms.addAll(ComposedVocabulary.fieldTerms(f)));
        }
        this.stopTerms = List.copyOf(terms);
        var alternation = terms.stream().map(t -> Pattern.quote(t).replace(" ", "\\E\\s+\\Q") + "s?")
                .collect(Collectors.joining("|"));
        this.customerPattern = Pattern.compile("(?i)\\b(?:for|of|me)\\s+([A-Z0-9][A-Z0-9 &.'-]{0,79}?)(?=\\s+(?:"
                + alternation + ")\\b|[?.!,]|$)");
    }

    public Grounding ground(String request, String tenantId, String correlationId) {
        if (request == null || request.isBlank())
            return result(Status.UNSUPPORTED, "", null, null, List.of(), List.of(), null, "Intent must not be empty.");
        String normalized = normalize(request);
        var trace = new ArrayList<Trace>();
        trace.add(new Trace("L0", request, normalized, "Case-fold, punctuation removal and whitespace normalization"));
        var subject = vocabulary.concepts().get(0).subject();
        String customer = extractCustomer(request);
        if (customer == null) return result(Status.NEEDS_CLARIFICATION, normalized, "customer", null,
                List.of(new Candidate(subject.entity(), subject.domain(), subject.field())), trace, null,
                "Which customer or account should this request use?");

        // A concept applies when all its anchors match; the one with most anchors wins, a tie is not guessed.
        var best = new ArrayList<Map.Entry<ComposedVocabulary.Concept, List<String>>>();
        for (var candidate : vocabulary.concepts()) {
            var hits = anchorHits(candidate, normalized);
            if (hits.size() < candidate.anchors().size()) continue;
            if (!best.isEmpty() && hits.size() > best.get(0).getValue().size()) best.clear();
            if (best.isEmpty() || hits.size() == best.get(0).getValue().size()) best.add(Map.entry(candidate, hits));
        }
        var concept = best.size() == 1 ? best.get(0).getKey() : null;
        var matched = concept == null ? List.<String>of() : best.get(0).getValue();
        trace.add(new Trace("L1", normalized, String.join("; ", matched),
                "Phrase matching against terms derived from the composed vocabulary (entity names, aliases, field names); vocabulary "
                        + vocabulary.fingerprint().substring(0, 12)));

        if (tenantId == null || tenantId.isBlank()) return result(Status.UNSUPPORTED, normalized, null, customer,
                List.of(), trace, null, "Authenticated tenant context is required; tenant is never accepted from model arguments.");
        if (concept == null) {
            var names = (best.isEmpty() ? vocabulary.concepts().stream() : best.stream().map(Map.Entry::getKey))
                    .map(ComposedVocabulary.Concept::name).collect(Collectors.joining(", "));
            return result(Status.UNSUPPORTED, normalized, null, customer, List.of(), trace, null, best.isEmpty()
                    ? "No composed concept covers this request. Declared concepts: " + names + "."
                    : "The request matches more than one concept: " + names + ".");
        }

        var entitiesUsed = concept.fragments().stream().map(f -> f.domain() + "." + f.entity()).distinct().toList();
        var attributes = concept.anchors().stream().flatMap(a -> a.orFields().stream()).toList();
        trace.add(new Trace("L2", String.join("; ", matched), concept.name(),
                "Concept declared by the composition and matched by its anchors"));
        trace.add(new Trace("L3", concept.name(), String.join(" + ", entitiesUsed),
                "Entities and owning domains resolved from the composed vocabulary"));
        trace.add(new Trace("L4", String.join(", ", attributes), concept.fragments().stream()
                .flatMap(f -> f.select().stream()).distinct().collect(Collectors.joining(", ")),
                "Fields each fragment selects, checked against readable vocabulary fields"));
        var filters = concept.fragments().stream().flatMap(f -> f.filters().entrySet().stream()
                .map(e -> f.entity() + "." + e.getKey() + "=" + e.getValue())).toList();
        trace.add(new Trace("L5", String.join(", ", filters), String.join(", ", filters),
                "Filter values validated against the owning domain's value domain"));
        var linkNames = concept.fragments().stream().map(ComposedVocabulary.FragmentSpec::link).filter(Objects::nonNull).toList();
        var path = concept.fragments().stream().map(ComposedVocabulary.FragmentSpec::id).collect(Collectors.joining(" -> "));
        trace.add(new Trace("L6", path, String.join(", ", linkNames),
                "Cross-domain links declared by the composition and checked against both vocabularies"));
        trace.add(new Trace("L7", String.join(" + ", entitiesUsed), concept.fragments().stream()
                .map(ComposedVocabulary.FragmentSpec::domain).distinct().collect(Collectors.joining("/")),
                "Ownership comes from the vocabulary that declares each entity, not from model choice"));

        var plan = plan(concept, customer, tenantId, correlationId);
        trace.add(new Trace("L8", "grounded semantic fragments", plan.fragments().size() + "-fragment OpenIntent plan",
                concept.fragments().stream().map(f -> f.id() + (f.after().isEmpty() ? "" : " after " + String.join("+", f.after())))
                        .collect(Collectors.joining("; "))));
        return result(Status.GROUNDED, normalized, concept.name(), customer, List.of(), trace, plan,
                ("Grounded. " + concept.note()).strip());
    }

    private OpenIntent.Plan plan(ComposedVocabulary.Concept concept, String customer, String tenantId, String correlationId) {
        var fragments = new ArrayList<OpenIntent.Fragment>();
        for (var f : concept.fragments()) {
            var intent = new LinkedHashMap<String, Object>();
            intent.put("read", f.entity());
            intent.put("select", f.select());
            var where = new LinkedHashMap<String, Object>();
            if (f.link() == null) {
                where.put(concept.subject().field(), customer);
            } else {
                var link = vocabulary.link(f.link());
                var parent = f.after().get(0);
                switch (String.valueOf(f.bind())) {
                    case "single" -> where.put(link.to().field(),
                            Map.of("$single", Map.of("from", parent + ".rows", "field", link.from().field())));
                    case "first" -> where.put(link.to().field(), "$" + parent + ".rows.0." + link.from().field());
                    case "map" -> where.put(link.to().field(),
                            Map.of("$map", Map.of("from", parent + ".rows", "field", link.from().field())));
                    default -> throw new IllegalStateException("Unknown bind '" + f.bind() + "' on fragment " + f.id());
                }
            }
            where.putAll(f.filters());
            intent.put("where", where);
            intent.put("take", f.take());
            fragments.add(new OpenIntent.Fragment(f.id(), f.domain(), f.after(), intent));
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("customerName", customer);
        input.put(SELECTION_FIELD, concept.selectedBy());
        return new OpenIntent.Plan(1, tenantId, correlationId, input, List.copyOf(fragments));
    }

    /**
     * Pure rebinding of a recorded plan to a CRM-verified customer id: the root fragment's name filter is replaced by an
     * id filter. It reads nothing but the plan, so replay never depends on the vocabulary version a worker carries.
     */
    public static OpenIntent.Plan bindSelection(OpenIntent.Plan plan, int customerId) {
        var field = String.valueOf(plan.input().getOrDefault(SELECTION_FIELD, "Id"));
        var fragments = new ArrayList<OpenIntent.Fragment>();
        boolean bound = false;
        for (var f : plan.fragments()) {
            if (!bound && f.after().isEmpty() && f.intent().get("where") instanceof Map<?, ?>) {
                var intent = new LinkedHashMap<>(f.intent());
                intent.put("where", Map.of(field, customerId));
                fragments.add(new OpenIntent.Fragment(f.id(), f.domain(), f.after(), intent));
                bound = true;
            } else fragments.add(f);
        }
        if (!bound) throw new IllegalStateException("The plan has no root fragment to bind the selection to.");
        return new OpenIntent.Plan(plan.schemaVersion(), plan.tenantId(), plan.correlationId(), plan.input(),
                List.copyOf(fragments));
    }

    private List<String> anchorHits(ComposedVocabulary.Concept concept, String normalized) {
        var hits = new ArrayList<String>();
        for (var anchor : concept.anchors()) {
            var terms = new ArrayList<>(ComposedVocabulary.entityTerms(vocabulary.entity(anchor.domain(), anchor.entity())));
            anchor.orFields().forEach(f -> terms.addAll(ComposedVocabulary.fieldTerms(f)));
            terms.stream().filter(t -> contains(normalized, t)).findFirst()
                    .ifPresent(t -> hits.add(anchor.domain() + "." + anchor.entity() + " via '" + t + "'"));
        }
        return hits;
    }

    private static boolean contains(String normalized, String term) {
        var padded = " " + normalized + " ";
        return padded.contains(" " + term + " ") || padded.contains(" " + term + "s ") || padded.contains(" " + term + "es ");
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim().replaceAll("\\s+", " ");
    }

    private String extractCustomer(String raw) {
        var m = customerPattern.matcher(raw);
        if (!m.find()) return null;
        var s = m.group(1).strip().replaceAll("[?.!,]+$", "");
        if (s.toLowerCase(Locale.ROOT).endsWith("'s")) s = s.substring(0, s.length() - 2);
        if (s.isBlank()) return null;
        // A captured phrase made only of vocabulary or function words ("open") is not a customer name.
        var words = normalize(s).split(" ");
        boolean onlyVocabulary = Arrays.stream(words)
                .allMatch(w -> w.isEmpty() || stopTerms.stream().anyMatch(t -> t.equals(w) || t.equals(w.replaceAll("s$", ""))));
        return onlyVocabulary ? null : s;
    }

    private static Grounding result(Status s, String n, String c, String customer, List<Candidate> candidates,
                                    List<Trace> trace, OpenIntent.Plan plan, String msg) {
        return new Grounding(s, n, c, customer, List.copyOf(candidates), List.copyOf(trace), plan, msg);
    }
}
