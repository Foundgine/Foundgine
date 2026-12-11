package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Domains plus the links that join them. Immutable and deterministic, so a workflow can build it from compiled-in metadata
 * and replay sees what the first execution saw. Every problem found is reported together, in the order the C# model reports it.
 */
public final class WorkflowModel {
    private final List<WorkflowDomainMetadata> domains;
    private final List<WorkflowLink> declared;
    private final List<WorkflowLink> links;
    private final Map<String, WorkflowDomainMetadata> domainByName = new LinkedHashMap<>();
    private final Map<String, WorkflowEntity> entities = new HashMap<>();
    private final Map<String, WorkflowLink> linkByKey = new HashMap<>();

    private WorkflowModel(List<WorkflowDomainMetadata> domains, List<WorkflowLink> declared, List<WorkflowLink> all) {
        this.domains = List.copyOf(domains);
        this.declared = List.copyOf(declared);
        this.links = List.copyOf(all);
        for (var d : domains) {
            domainByName.put(d.domain(), d);
            for (var e : d.entities()) entities.put(d.domain() + "\u0000" + e.name(), e);
        }
        for (var l : all) linkByKey.put(l.fromDomain() + "\u0000" + l.fromEntity() + "\u0000" + l.name(), l);
    }

    public List<WorkflowDomainMetadata> domains() { return domains; }

    /** Declared links plus the links derived from relationships with known join fields. */
    public List<WorkflowLink> links() { return links; }

    /** Only the links that were passed to {@link #compose}; composing {@code domains()} with these gives this model again. */
    public List<WorkflowLink> declaredLinks() { return declared; }

    public WorkflowDomainMetadata domain(String name) {
        var d = domainByName.get(name);
        if (d == null) throw new StitchingException("Unknown domain '" + name + "'.");
        return d;
    }

    public WorkflowEntity entity(String domain, String entity) {
        var e = entities.get(domain + "\u0000" + entity);
        if (e == null) throw new StitchingException("Unknown entity '" + domain + "." + entity + "'.");
        return e;
    }

    /** The link named {@code name} that starts at the entity. */
    public WorkflowLink link(String domain, String entity, String name) {
        var l = linkByKey.get(domain + "\u0000" + entity + "\u0000" + name);
        if (l == null) throw new StitchingException("'" + domain + "." + entity + "' has no link '" + name + "'.");
        return l;
    }

    /** Starts a plan at an entity of a domain (the C# extension method {@code model.From(...)}). */
    public GraphBuilder from(String domain, String entity) { return new GraphBuilder(this, domain, entity); }

    public static WorkflowModel compose(List<WorkflowDomainMetadata> domains, List<WorkflowLink> links) {
        Objects.requireNonNull(domains);
        Objects.requireNonNull(links);
        var errors = new ArrayList<String>();

        // A relationship with known join fields is a link inside its domain, so plans follow both the same way.
        var all = new ArrayList<>(links);
        for (var d : domains)
            for (var e : d.entities())
                for (var r : e.relationships())
                    if (r.sourceField() != null && r.targetField() != null)
                        all.add(new WorkflowLink(r.name(), d.domain(), e.name(), r.sourceField(), d.domain(), r.target(), r.targetField(), r.cardinality()));

        for (var g : duplicates(domains, WorkflowDomainMetadata::domain))
            errors.add("Domain '" + g + "' is registered more than once.");
        var byDomain = new LinkedHashMap<String, WorkflowDomainMetadata>();
        for (var d : domains) byDomain.putIfAbsent(d.domain(), d);

        for (var d : domains) {
            for (var g : duplicates(d.entities(), WorkflowEntity::name))
                errors.add(d.domain() + "." + g + " is declared more than once.");
            for (var e : d.entities()) {
                // A non-readable entity publishes no fields, so only readable entities have a key to check.
                if (e.readable() && !e.fields().contains(e.key()) && !e.internalFields().contains(e.key()))
                    errors.add(d.domain() + "." + e.name() + ": key '" + e.key() + "' is not one of its fields.");
                for (var s : e.scopes())
                    if (!e.fields().contains(s.field()) && !e.internalFields().contains(s.field()))
                        errors.add(d.domain() + "." + e.name() + ": claim scope '" + s.claim() + "' names unknown field '" + s.field() + "'.");
            }
        }

        var linkCounts = new LinkedHashMap<String, Integer>();
        var linkNames = new HashMap<String, WorkflowLink>();
        for (var l : all) {
            var key = l.fromDomain() + "\u0000" + l.fromEntity() + "\u0000" + l.name();
            linkCounts.merge(key, 1, Integer::sum);
            linkNames.putIfAbsent(key, l);
        }
        for (var c : linkCounts.entrySet())
            if (c.getValue() > 1) {
                var l = linkNames.get(c.getKey());
                errors.add("Link '" + l.name() + "' starts at " + l.fromDomain() + "." + l.fromEntity() + " more than once.");
            }

        for (var l : all) {
            checkEnd(errors, byDomain, l.name(), l.fromDomain(), l.fromEntity(), l.fromField());
            checkEnd(errors, byDomain, l.name(), l.toDomain(), l.toEntity(), l.toField());
        }

        if (!errors.isEmpty())
            throw new StitchingException("The workflow model is invalid:\n"
                + errors.stream().map(e -> " - " + e).collect(Collectors.joining("\n")));
        return new WorkflowModel(domains, links, all);
    }

    /** Keys that occur more than once, in order of first appearance (LINQ GroupBy order). */
    private static <T> List<String> duplicates(List<T> items, java.util.function.Function<T, String> key) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var i : items) counts.merge(key.apply(i), 1, Integer::sum);
        return counts.entrySet().stream().filter(c -> c.getValue() > 1).map(Map.Entry::getKey).toList();
    }

    /** Compiles a semantic-composition concept into the same fluent graph consumed by StitchSession.
     * The subject key is supplied by the trusted caller; fragment fields, filters, limits and relationship paths
     * come from the generated composition contract. */
    public ExecutionGraph build(WorkflowConceptDefinition concept, Object subjectValue) {
        Objects.requireNonNull(concept);
        Objects.requireNonNull(subjectValue);
        if (concept.fragments().isEmpty()) throw new StitchingException("Concept '" + concept.name() + "' has no fragments.");
        var first = concept.fragments().get(0);
        if (!first.domain().equals(concept.subjectDomain()) || !first.entity().equals(concept.subjectEntity())
                || !first.after().isEmpty() || first.link() != null)
            throw new StitchingException("Concept '" + concept.name() + "' must begin with its subject fragment.");

        var builder = from(concept.subjectDomain(), concept.subjectEntity());
        var paths = new LinkedHashMap<String, List<String>>();
        for (var fragment : concept.fragments()) {
            List<String> path;
            if (fragment.after().isEmpty()) {
                if (!paths.isEmpty() || !fragment.id().equals(first.id()))
                    throw new StitchingException("Concept '" + concept.name() + "' has more than one root fragment.");
                path = List.of();
                builder.where(concept.selectedBy(), subjectValue);
            } else {
                if (fragment.after().size() != 1 || fragment.link() == null || !paths.containsKey(fragment.after().get(0)))
                    throw new StitchingException("Concept '" + concept.name() + "' fragment '" + fragment.id() + "' needs one earlier parent and a link.");
                var next = new ArrayList<>(paths.get(fragment.after().get(0)));
                next.add(fragment.link());
                path = List.copyOf(next);
                builder.include(path.get(0));
                for (int i = 1; i < path.size(); i++) builder.thenInclude(path.get(i));
            }
            builder.select(fragment.select().toArray(String[]::new));
            for (var filter : fragment.filters().entrySet()) {
                if (filter.getValue() == null)
                    throw new StitchingException("Concept '" + concept.name() + "' fragment '" + fragment.id() + "' has a null filter '" + filter.getKey() + "'.");
                builder.where(filter.getKey(), filter.getValue());
            }
            builder.take(fragment.take());
            paths.put(fragment.id(), path);
        }
        return builder.build();
    }

    private static void checkEnd(List<String> errors, Map<String, WorkflowDomainMetadata> domains, String link,
                                 String domain, String entity, String field) {
        var d = domains.get(domain);
        if (d == null) { errors.add("Link '" + link + "' names unregistered domain '" + domain + "'."); return; }
        var e = d.entities().stream().filter(x -> x.name().equals(entity)).findFirst().orElse(null);
        if (e == null) { errors.add("Link '" + link + "' names unknown entity '" + domain + "." + entity + "'."); return; }
        if (!e.fields().contains(field) && !e.internalFields().contains(field))
            errors.add("Link '" + link + "' names unknown field '" + domain + "." + entity + "." + field + "'.");
    }
}
