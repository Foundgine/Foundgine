package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import static com.foundgine.workflow.Shape.*;
import java.util.*;

/**
 * The model as JSON ({@code foundgine.workflow-model.v1}), so a model compiled in one language is read in the other:
 * the C# generator can emit it and a Java workflow load it. Reading composes (and so validates) the model.
 */
public final class WorkflowModelJson {
    private WorkflowModelJson() {}

    public static final String SCHEMA = "foundgine.workflow-model.v1";

    public static WorkflowModel read(String json) { return fromValue(Json.parse(json)); }

    public static WorkflowModel fromValue(Object value) {
        if (!(value instanceof Map<?, ?>)) throw new StitchingException("Not a " + SCHEMA + " document.");
        var root = obj(value, "The document");
        if (!SCHEMA.equals(root.get("schema"))) throw new StitchingException("Not a " + SCHEMA + " document.");
        var domains = new ArrayList<WorkflowDomainMetadata>();
        for (var d : list(root, "domains")) domains.add(domain(obj(d, "A domain")));
        var links = new ArrayList<WorkflowLink>();
        for (var l : list(root, "links")) links.add(link(obj(l, "A link")));
        return WorkflowModel.compose(domains, links);
    }

    public static WorkflowDomainMetadata domain(Map<String, Object> d) {
        var entities = new ArrayList<WorkflowEntity>();
        for (var item : list(d, "entities")) {
            var e = obj(item, "An entity");
            var aliases = new ArrayList<WorkflowAlias>();
            for (var a : optional(e, "aliases")) {
                var m = obj(a, "An alias");
                aliases.add(new WorkflowAlias(str(m, "alias"), integer(m, "weight")));
            }
            var relationships = new ArrayList<WorkflowRelationship>();
            for (var r : optional(e, "relationships")) {
                var m = obj(r, "A relationship");
                relationships.add(new WorkflowRelationship(str(m, "name"), str(m, "target"), nullableStr(m, "sourceField"),
                    nullableStr(m, "targetField"), cardinality(m.get("cardinality"))));
            }
            var scopes = new ArrayList<WorkflowScope>();
            for (var s : optional(e, "scopes")) {
                var m = obj(s, "A scope");
                scopes.add(new WorkflowScope(str(m, "claim"), str(m, "field")));
            }
            entities.add(new WorkflowEntity(str(e, "name"), bool(e, "readable"), str(e, "key"), strings(e, "fields", true),
                strings(e, "internalFields", false), aliases, relationships, scopes, Boolean.TRUE.equals(e.get("nestedOnly"))));
        }
        return new WorkflowDomainMetadata(str(d, "domain"), str(d, "taskQueue"), str(d, "tenantField"), entities);
    }

    public static WorkflowLink link(Map<String, Object> l) {
        return new WorkflowLink(str(l, "name"), str(l, "fromDomain"), str(l, "fromEntity"), str(l, "fromField"),
            str(l, "toDomain"), str(l, "toEntity"), str(l, "toField"), cardinality(l.get("cardinality")));
    }

    /** Domains and declared links as plain maps and lists; {@link Json#canonical} turns them into the canonical text. */
    public static Map<String, Object> toValue(WorkflowModel model) {
        var root = new LinkedHashMap<String, Object>();
        root.put("schema", SCHEMA);
        root.put("domains", model.domains().stream().map(WorkflowModelJson::toValue).toList());
        root.put("links", model.declaredLinks().stream().map(WorkflowModelJson::toValue).toList());
        return root;
    }

    public static Map<String, Object> toValue(WorkflowDomainMetadata d) {
        var m = new LinkedHashMap<String, Object>();
        m.put("domain", d.domain());
        m.put("taskQueue", d.taskQueue());
        m.put("tenantField", d.tenantField());
        m.put("entities", d.entities().stream().map(e -> {
            var x = new LinkedHashMap<String, Object>();
            x.put("name", e.name());
            x.put("readable", e.readable());
            x.put("key", e.key());
            x.put("fields", e.fields());
            x.put("internalFields", e.internalFields());
            x.put("aliases", e.aliases().stream().map(a -> {
                var y = new LinkedHashMap<String, Object>();
                y.put("alias", a.alias());
                y.put("weight", a.weight());
                return y;
            }).toList());
            x.put("relationships", e.relationships().stream().map(r -> {
                var y = new LinkedHashMap<String, Object>();
                y.put("name", r.name());
                y.put("target", r.target());
                y.put("sourceField", r.sourceField());
                y.put("targetField", r.targetField());
                y.put("cardinality", r.cardinality().name());
                return y;
            }).toList());
            x.put("scopes", e.scopes().stream().map(s -> {
                var y = new LinkedHashMap<String, Object>();
                y.put("claim", s.claim());
                y.put("field", s.field());
                return y;
            }).toList());
            x.put("nestedOnly", e.nestedOnly());
            return x;
        }).toList());
        return m;
    }

    public static Map<String, Object> toValue(WorkflowLink l) {
        var m = new LinkedHashMap<String, Object>();
        m.put("name", l.name());
        m.put("fromDomain", l.fromDomain());
        m.put("fromEntity", l.fromEntity());
        m.put("fromField", l.fromField());
        m.put("toDomain", l.toDomain());
        m.put("toEntity", l.toEntity());
        m.put("toField", l.toField());
        m.put("cardinality", l.cardinality().name());
        return m;
    }

    private static Cardinality cardinality(Object v) {
        if ("MANY".equals(v)) return Cardinality.MANY;
        if ("ONE".equals(v)) return Cardinality.ONE;
        throw new StitchingException("Cardinality must be \"ONE\" or \"MANY\".");
    }
}
