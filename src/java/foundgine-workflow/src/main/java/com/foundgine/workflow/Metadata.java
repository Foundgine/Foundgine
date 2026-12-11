package com.foundgine.workflow;

import java.util.List;
import java.util.Map;

/** The metadata records, one to one with Metadata.cs. */
public final class Metadata {
    private Metadata() {}

    public record WorkflowAlias(String alias, int weight) {}

    /** The two fields are null when the source of the metadata (a published vocabulary) does not state them; links then carry the join. */
    public record WorkflowRelationship(String name, String target, String sourceField, String targetField, Cardinality cardinality) {}

    /** A claim scope the owning domain will enforce on reads of the entity: the claim narrows {@code field}. */
    public record WorkflowScope(String claim, String field) {}

    /** {@code nestedOnly}: the role may reach the entity through a relationship but not start a plan at it. */
    public record WorkflowEntity(String name, boolean readable, String key, List<String> fields, List<String> internalFields,
                                 List<WorkflowAlias> aliases, List<WorkflowRelationship> relationships,
                                 List<WorkflowScope> scopes, boolean nestedOnly) {}

    public record WorkflowDomainMetadata(String domain, String taskQueue, String tenantField, List<WorkflowEntity> entities) {}

    /** A join between two entities, across or inside a domain: {@code fromField} of a parent row selects the rows whose {@code toField} equals it. */
    public record WorkflowLink(String name, String fromDomain, String fromEntity, String fromField,
                               String toDomain, String toEntity, String toField, Cardinality cardinality) {}

    /** A declarative read fragment from the semantic composition contract. */
    public record WorkflowPlanFragment(String id, String domain, String entity, List<String> select,
                                       List<String> after, String link, Map<String, Object> filters, int take) {}

    /** A named cross-domain concept that can be compiled into an ExecutionGraph. */
    public record WorkflowConceptDefinition(String name, String subjectDomain, String subjectEntity,
                                            String subjectField, String selectedBy, List<WorkflowPlanFragment> fragments) {}
}
