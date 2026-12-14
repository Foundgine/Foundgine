package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import static com.foundgine.workflow.Shape.*;
import java.util.*;

/** Reads a domain's published vocabulary ({@code foundgine.semantic-vocabulary.v1}), for domains whose Foundgine model is not in this language. */
public final class VocabularyContract {
    private VocabularyContract() {}

    public static final String SCHEMA = "foundgine.semantic-vocabulary.v1";

    public static WorkflowDomainMetadata read(String json, String expectedDomain) {
        if (!(Json.parse(json) instanceof Map<?, ?> raw)) throw new StitchingException("Not a " + SCHEMA + " document.");
        var root = obj(raw, "The document");
        if (!SCHEMA.equals(root.get("schema"))) throw new StitchingException("Not a " + SCHEMA + " document.");
        var domain = str(root, "domain");
        if (!domain.equals(expectedDomain))
            throw new StitchingException("Vocabulary is for domain '" + domain + "', expected '" + expectedDomain + "'.");

        var entities = new ArrayList<WorkflowEntity>();
        for (var item : list(root, "entities")) {
            var e = obj(item, "An entity");
            var aliases = new ArrayList<WorkflowAlias>();
            for (var a : list(e, "aliases")) {
                var m = obj(a, "An alias");
                aliases.add(new WorkflowAlias(str(m, "alias"), integer(m, "weight")));
            }
            var relationships = new ArrayList<WorkflowRelationship>();
            for (var r : list(e, "relationships")) {
                var m = obj(r, "A relationship");
                relationships.add(new WorkflowRelationship(str(m, "name"), str(m, "target"), nullableStr(m, "sourceField"), nullableStr(m, "targetField"),
                    "MANY".equals(m.get("cardinality")) ? Cardinality.MANY : Cardinality.ONE));
            }
            var readable = bool(e, "readable");
            entities.add(new WorkflowEntity(str(e, "name"), readable, str(e, "key"),
                strings(e, "fields", true), strings(e, "internalFields", true), aliases, relationships, List.of(), false));
        }
        return new WorkflowDomainMetadata(domain, domain, str(root, "tenantField"), entities);
    }
}
