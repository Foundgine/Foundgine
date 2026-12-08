package com.enterprise.orchestration.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The orchestration's only semantic model: the vocabulary of every domain registered in
 * contracts/semantic/composition.v1.json, each published from that domain's own Foundgine declaration
 * (scripts/semantic-vocabulary.py), composed by that same file. The composition only registers domains and references
 * vocabulary elements; this loader rejects any reference that does not resolve, so the orchestration cannot hold a
 * semantic declaration of its own.
 */
public final class ComposedVocabulary {
    public record Alias(String alias, int weight) {}
    public record Entity(String domain, String name, String key, boolean readable, List<String> fields,
                         List<String> internalFields, List<Alias> aliases, Map<String, List<String>> values,
                         List<String> relatedEntities) {}
    public record Ref(String domain, String entity, String field) {}
    public record Link(String name, Ref from, Ref to) {}
    public record Anchor(String domain, String entity, List<String> orFields) {}
    public record FragmentSpec(String id, String domain, String entity, List<String> select, List<String> after,
                               String link, String bind, Map<String, String> filters, int take) {}
    public record Concept(String name, Ref subject, String selectedBy, List<Anchor> anchors,
                          List<FragmentSpec> fragments, String note) {}

    /** Largest list the domains' read grammar accepts in one filter (ErpIntentSpec.MAX_IN, CrmIntentSpec.MaxIn). */
    public static final int MAX_LIST_VALUES = 50;
    /** Largest plan the stitcher runs (IntentStitcher.MAX_FRAGMENTS). */
    public static final int MAX_FRAGMENTS = 8;
    private static final Pattern DOMAIN_NAME = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final String COMPOSITION = "composition.v1.json";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, Entity> entities = new LinkedHashMap<>();
    private final Map<String, String> domainQueues = new LinkedHashMap<>();
    private final Map<String, String> tenantFields = new LinkedHashMap<>();
    private final Map<String, Link> links = new LinkedHashMap<>();
    private final List<Concept> concepts = new ArrayList<>();
    private final String fingerprint;

    /** Loads the composition and the vocabulary of each registered domain (Maven copies contracts/semantic into the jar). */
    public static ComposedVocabulary load() {
        return parse(resource(COMPOSITION), ComposedVocabulary::resource);
    }

    /** @param vocabularies returns the content of a vocabulary file named by the composition's domain registry. */
    public static ComposedVocabulary parse(String compositionJson, Function<String, String> vocabularies) {
        return new ComposedVocabulary(compositionJson, vocabularies);
    }

    private static String resource(String file) {
        var path = "semantic/" + file;
        try (InputStream in = ComposedVocabulary.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("Missing semantic contract resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode tree(String json) {
        try {
            return JSON.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private ComposedVocabulary(String compositionJson, Function<String, String> vocabularies) {
        var composition = tree(compositionJson);
        var raw = new StringBuilder();
        for (var d : composition.path("domains")) {
            var domain = d.path("name").asText();
            var queue = d.path("taskQueue").asText();
            if (!DOMAIN_NAME.matcher(domain).matches() || queue.isBlank())
                throw new IllegalStateException("Domain registration needs a lower-case name and a taskQueue: " + d);
            if (domainQueues.containsValue(queue) || domainQueues.put(domain, queue) != null)
                throw new IllegalStateException("Domain '" + domain + "' or its task queue is registered twice.");
            var text = vocabularies.apply(d.path("vocabulary").asText());
            raw.append(text).append('\n');
            var doc = tree(text);
            if (!domain.equals(doc.path("domain").asText()))
                throw new IllegalStateException("Vocabulary of domain '" + domain + "' declares another domain.");
            tenantFields.put(domain, doc.path("tenantField").asText("TenantId"));
            for (var e : doc.path("entities")) {
                var values = new LinkedHashMap<String, List<String>>();
                e.path("values").fields().forEachRemaining(f -> values.put(f.getKey(), strings(f.getValue())));
                var aliases = new ArrayList<Alias>();
                for (var a : e.path("aliases")) aliases.add(new Alias(a.path("alias").asText(), a.path("weight").asInt()));
                var related = new ArrayList<String>();
                for (var r : e.path("relationships")) related.add(r.path("target").asText());
                entities.put(domain + "." + e.path("name").asText(), new Entity(domain, e.path("name").asText(),
                        e.path("key").asText(), e.path("readable").asBoolean(), strings(e.path("fields")),
                        strings(e.path("internalFields")), List.copyOf(aliases), Map.copyOf(values), List.copyOf(related)));
            }
        }
        if (domainQueues.isEmpty()) throw new IllegalStateException("The composition registers no domain.");
        for (var l : composition.path("links")) {
            var link = new Link(l.path("name").asText(), ref(l.path("from")), ref(l.path("to")));
            requireField(link.from(), "link " + link.name());
            requireField(link.to(), "link " + link.name());
            // Inside one domain the owning model already declares the relationship; a link may only follow it.
            if (link.from().domain().equals(link.to().domain())
                    && !entity(link.from().domain(), link.from().entity()).relatedEntities().contains(link.to().entity()))
                throw new IllegalStateException("link " + link.name() + ": the " + link.from().domain()
                        + " model declares no relationship " + link.from().entity() + " -> " + link.to().entity());
            links.put(link.name(), link);
        }
        for (var c : composition.path("concepts")) concepts.add(concept(c));
        this.fingerprint = sha256(raw.append(compositionJson).toString());
    }

    private Concept concept(JsonNode c) {
        var name = c.path("name").asText();
        var subject = ref(c.path("subject"));
        requireField(subject, "concept " + name + " subject");
        var selectedBy = c.path("subject").path("selectedBy").asText(entity(subject.domain(), subject.entity()).key());
        requireField(new Ref(subject.domain(), subject.entity(), selectedBy), "concept " + name + " selectedBy");
        var anchors = new ArrayList<Anchor>();
        for (var a : c.path("anchors")) {
            var anchor = new Anchor(a.path("domain").asText(), a.path("entity").asText(), strings(a.path("orFields")));
            var e = entity(anchor.domain(), anchor.entity());
            anchor.orFields().forEach(f -> requireField(new Ref(e.domain(), e.name(), f), "concept " + name + " anchor"));
            anchors.add(anchor);
        }
        var fragments = new ArrayList<FragmentSpec>();
        var seen = new LinkedHashMap<String, FragmentSpec>();
        if (anchors.isEmpty()) throw new IllegalStateException("concept " + name + ": needs at least one anchor");
        for (var f : c.path("fragments")) {
            var filters = new LinkedHashMap<String, String>();
            f.path("filters").fields().forEachRemaining(x -> filters.put(x.getKey(), x.getValue().asText()));
            var spec = new FragmentSpec(f.path("id").asText(), f.path("domain").asText(), f.path("entity").asText(),
                    strings(f.path("select")), strings(f.path("after")), f.path("link").asText(null),
                    f.path("bind").asText(null), Map.copyOf(filters), f.path("take").asInt(100));
            var e = entity(spec.domain(), spec.entity());
            var what = "concept " + name + " fragment " + spec.id();
            if (seen.containsKey(spec.id())) throw new IllegalStateException(what + ": duplicate id");
            spec.select().forEach(s -> requireField(new Ref(e.domain(), e.name(), s), what));
            for (var after : spec.after())
                if (!seen.containsKey(after)) throw new IllegalStateException(what + ": after '" + after + "' must precede it");
            if (spec.link() != null) {
                var link = links.get(spec.link());
                if (link == null) throw new IllegalStateException(what + ": unknown link " + spec.link());
                if (!link.to().domain().equals(spec.domain()) || !link.to().entity().equals(spec.entity()))
                    throw new IllegalStateException(what + ": link " + spec.link() + " does not end at this entity");
                if (spec.after().isEmpty()) throw new IllegalStateException(what + ": a linked fragment needs a parent in 'after'");
                var parent = seen.get(spec.after().get(0));
                if (!link.from().domain().equals(parent.domain()) || !link.from().entity().equals(parent.entity()))
                    throw new IllegalStateException(what + ": link " + spec.link() + " does not start at parent " + parent.id());
                if (!parent.select().contains(link.from().field()))
                    throw new IllegalStateException(what + ": parent " + parent.id() + " does not select " + link.from().field());
                if (spec.bind() == null || !List.of("single", "first", "map").contains(spec.bind()))
                    throw new IllegalStateException(what + ": bind must be single, first or map");
                if (spec.bind().equals("map") && parent.take() > MAX_LIST_VALUES)
                    throw new IllegalStateException(what + ": parent " + parent.id() + " may return " + parent.take()
                            + " rows but a list filter holds at most " + MAX_LIST_VALUES);
            }
            // The first fragment is the subject lookup; every other one is reached through a declared link.
            if (seen.isEmpty()) {
                if (spec.link() != null || !spec.domain().equals(subject.domain()) || !spec.entity().equals(subject.entity()))
                    throw new IllegalStateException(what + ": the first fragment must read the concept subject");
            } else if (spec.link() == null) throw new IllegalStateException(what + ": needs a link");
            spec.filters().forEach((field, value) -> {
                requireField(new Ref(e.domain(), e.name(), field), what);
                var domain = e.values().get(field);
                if (domain != null && !domain.contains(value))
                    throw new IllegalStateException(what + ": filter value '" + value + "' is not in " + domain);
            });
            seen.put(spec.id(), spec);
            fragments.add(spec);
        }
        if (fragments.isEmpty() || fragments.size() > MAX_FRAGMENTS)
            throw new IllegalStateException("concept " + name + ": needs 1 to " + MAX_FRAGMENTS + " fragments");
        return new Concept(name, subject, selectedBy, List.copyOf(anchors), List.copyOf(fragments),
                c.path("note").asText(""));
    }

    public Entity entity(String domain, String name) {
        var e = entities.get(domain + "." + name);
        if (e == null) throw new IllegalStateException("The composed vocabulary has no entity " + domain + "." + name);
        return e;
    }

    public boolean hasEntity(String domain, String name) { return entities.containsKey(domain + "." + name); }
    public Link link(String name) { return links.get(name); }
    public List<Link> links() { return List.copyOf(links.values()); }
    /** The field a domain scopes by itself; callers never filter on it. */
    public String tenantField(String domain) { return tenantFields.get(domain); }
    /** Registered domain -> task queue, in composition order. A plan cannot reach any other queue. */
    public Map<String, String> domainQueues() { return Collections.unmodifiableMap(domainQueues); }
    public List<Concept> concepts() { return List.copyOf(concepts); }
    public List<Entity> entities() { return List.copyOf(entities.values()); }
    /** Hash of the composition and vocabulary files, recorded in the grounding trace so a snapshot names the vocabulary it used. */
    public String fingerprint() { return fingerprint; }

    /** Lower-case lexical terms for an entity: its name as words plus its aliases. Derived, never listed by hand. */
    public static List<String> entityTerms(Entity e) {
        var terms = new ArrayList<String>();
        terms.add(words(e.name()));
        for (var a : e.aliases()) terms.add(words(a.alias()));
        return terms.stream().distinct().toList();
    }

    /** Terms for a field: the words of its name, and the words without the trailing noun (TrackingNumber -> tracking). */
    public static List<String> fieldTerms(String field) {
        var phrase = words(field);
        var terms = new ArrayList<String>();
        terms.add(phrase);
        int space = phrase.lastIndexOf(' ');
        if (space > 0) terms.add(phrase.substring(0, space));
        return terms;
    }

    static String words(String identifier) {
        return identifier.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("[^A-Za-z0-9]+", " ")
                .trim().toLowerCase(Locale.ROOT);
    }

    private void requireField(Ref ref, String what) {
        var e = entity(ref.domain(), ref.entity());
        if (!e.fields().contains(ref.field()))
            throw new IllegalStateException(what + ": " + ref.domain() + "." + ref.entity() + "." + ref.field()
                    + " is not a readable field in the vocabulary");
    }

    private static Ref ref(JsonNode n) { return new Ref(n.path("domain").asText(), n.path("entity").asText(), n.path("field").asText()); }

    private static List<String> strings(JsonNode n) {
        var out = new ArrayList<String>();
        n.forEach(x -> out.add(x.asText()));
        return List.copyOf(out);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
