namespace Foundgine.Workflow;

public enum Cardinality { One, Many }

public sealed record WorkflowAlias(string Alias, int Weight);

/// <summary>A relationship of one entity. The join fields are null only when an endpoint is not published as readable to orchestration.</summary>
public sealed record WorkflowRelationship(string Name, string Target, string? SourceField, string? TargetField, Cardinality Cardinality);

/// <summary>A claim scope the owning domain will enforce on reads of the entity: the claim narrows <c>Field</c>.</summary>
public sealed record WorkflowScope(string Claim, string Field);

public sealed record WorkflowEntity(
    string Name, bool Readable, string Key,
    IReadOnlyList<string> Fields, IReadOnlyList<string> InternalFields,
    IReadOnlyList<WorkflowAlias> Aliases, IReadOnlyList<WorkflowRelationship> Relationships,
    IReadOnlyList<WorkflowScope> Scopes,
    // True when the role may reach the entity through a relationship but not start a plan at it.
    bool NestedOnly = false);

public sealed record WorkflowDomainMetadata(string Domain, string TaskQueue, string TenantField, IReadOnlyList<WorkflowEntity> Entities);

/// <summary>A join between two entities, across or inside a domain: <c>FromField</c> of a parent row selects the rows whose <c>ToField</c> equals it.</summary>
public sealed record WorkflowLink(
    string Name, string FromDomain, string FromEntity, string FromField,
    string ToDomain, string ToEntity, string ToField, Cardinality Cardinality);

/// <summary>A declarative read fragment from the semantic composition contract.</summary>
public sealed record WorkflowPlanFragment(
    string Id, string Domain, string Entity, IReadOnlyList<string> Select, IReadOnlyList<string> After,
    string? Link, IReadOnlyDictionary<string, object?> Filters, int Take);

/// <summary>A named cross-domain concept that can be compiled into an ExecutionGraph.</summary>
public sealed record WorkflowConceptDefinition(
    string Name, string SubjectDomain, string SubjectEntity, string SubjectField, string SelectedBy,
    IReadOnlyList<WorkflowPlanFragment> Fragments);
