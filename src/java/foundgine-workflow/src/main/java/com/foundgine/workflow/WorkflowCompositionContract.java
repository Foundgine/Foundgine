package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import java.util.*;
import static com.foundgine.workflow.Shape.*;

/** Reads orchestration references from foundgine.semantic-composition.v1. Domain-local links are supplied by each
 * domain's VocabularyContract relationship metadata, not duplicated in the composition. */
public final class WorkflowCompositionContract {
    private WorkflowCompositionContract() {}
    public static final String SCHEMA = "foundgine.semantic-composition.v1";

    public static List<WorkflowLink> readCrossDomainLinks(String json) {
        var root = obj(Json.parse(json), "The composition");
        requireSchema(root);
        var links = new ArrayList<WorkflowLink>();
        for (var value : list(root, "links")) {
            var link = obj(value, "A composition link");
            var from = obj(link.get("from"), "A link's from endpoint");
            var to = obj(link.get("to"), "A link's to endpoint");
            var fromDomain = str(from, "domain");
            var toDomain = str(to, "domain");
            if (fromDomain.equals(toDomain))
                throw new StitchingException("Composition link '" + str(link, "name") + "' is intra-domain; declare it in relationships.yaml.");
            var cardinality = switch (str(link, "cardinality")) {
                case "ONE" -> Cardinality.ONE;
                case "MANY" -> Cardinality.MANY;
                default -> throw new StitchingException("Unknown relationship cardinality '" + link.get("cardinality") + "'.");
            };
            links.add(new WorkflowLink(str(link, "name"), fromDomain, str(from, "entity"), str(from, "field"),
                toDomain, str(to, "entity"), str(to, "field"), cardinality));
        }
        return List.copyOf(links);
    }

    public static WorkflowConceptDefinition readConcept(String json, String name) {
        var root = obj(Json.parse(json), "The composition");
        requireSchema(root);
        Map<String, Object> concept = null;
        for (var value : list(root, "concepts")) {
            var candidate = obj(value, "A concept");
            if (str(candidate, "name").equals(name)) {
                if (concept != null) throw new StitchingException("The composition has duplicate concept '" + name + "'.");
                concept = candidate;
            }
        }
        if (concept == null) throw new StitchingException("The composition has no concept '" + name + "'.");
        var subject = obj(concept.get("subject"), "A concept subject");
        var fragments = new ArrayList<WorkflowPlanFragment>();
        for (var value : list(concept, "fragments")) {
            var f = obj(value, "A concept fragment");
            var filters = f.containsKey("filters") ? obj(f.get("filters"), "Fragment filters") : Map.<String, Object>of();
            fragments.add(new WorkflowPlanFragment(str(f, "id"), str(f, "domain"), str(f, "entity"),
                strings(f, "select", true), strings(f, "after", false), nullableStr(f, "link"),
                Map.copyOf(filters), integer(f, "take")));
        }
        return new WorkflowConceptDefinition(name, str(subject, "domain"), str(subject, "entity"),
            str(subject, "field"), str(subject, "selectedBy"), List.copyOf(fragments));
    }

    private static void requireSchema(Map<String, Object> root) {
        if (!SCHEMA.equals(str(root, "schema"))) throw new StitchingException("Not a " + SCHEMA + " document.");
    }
}
