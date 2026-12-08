namespace Foundgine.Stitching;

/// <summary>Collects the declarations of one stitching model. Opaque to applications; validated and frozen by <c>Build()</c>.</summary>
internal sealed class StitchingContext
{
    public string Note { get; set; } = "";
    public List<DomainDefinition> Domains { get; } = [];
    public List<LinkDefinition> Links { get; } = [];
    public List<ConceptDefinition> Concepts { get; } = [];

    /// <summary>The contract type of each declared entity; one type belongs to one domain.</summary>
    public Dictionary<Type, EntityDefinition> Entities { get; } = new();

    public EntityDefinition AddEntity(DomainDefinition domain, Type modelType)
    {
        var definition = new EntityDefinition(domain.Name, modelType);
        if (!Entities.TryAdd(modelType, definition))
            throw new InvalidOperationException(
                $"Semantic model '{modelType.Name}' is configured more than once (domain '{Entities[modelType].Domain}' and '{domain.Name}').");
        domain.Entities.Add(definition);
        return definition;
    }
}

internal sealed class DomainDefinition(string name, string taskQueue, string vocabulary)
{
    public string Name { get; } = name;
    public string TaskQueue { get; } = taskQueue;
    public string Vocabulary { get; } = vocabulary;
    public List<EntityDefinition> Entities { get; } = [];
}

internal sealed class EntityDefinition(string domain, Type modelType)
{
    public string Domain { get; } = domain;
    public Type ModelType { get; } = modelType;

    /// <summary>The semantic entity name; defaults to the model type name, as in the reference.</summary>
    public string EntityName { get; set; } = modelType.Name;
}

/// <summary>One <c>HasRelationship</c> chain being filled in.</summary>
internal sealed class LinkDefinition(string name, Type sourceModel, Type targetModel)
{
    public string Name { get; } = name;
    public Type SourceModel { get; } = sourceModel;
    public Type TargetModel { get; } = targetModel;
    public Type? SourceEntity { get; set; }
    public Type? TargetEntity { get; set; }
    public bool ForeignKeyOnTarget { get; set; } = true;
    public MemberRef? ForeignKey { get; set; }
    public MemberRef? References { get; set; }
}

internal sealed class ConceptDefinition(string name)
{
    public string Name { get; } = name;
    public string Note { get; set; } = "";
    public Type? SubjectType { get; set; }
    public string? SubjectField { get; set; }
    public string? SelectedBy { get; set; }
    public List<AnchorDefinition> Anchors { get; } = [];
    public List<FragmentDefinition> Fragments { get; } = [];
}

internal sealed class AnchorDefinition(Type entity, IReadOnlyList<string> orFields)
{
    public Type Entity { get; } = entity;
    public IReadOnlyList<string> OrFields { get; } = orFields;
}

internal sealed class FragmentDefinition(string id)
{
    public string Id { get; } = id;
    public Type? EntityType { get; set; }

    /// <summary>Set when <c>Reads</c>/<c>Where</c> mix fields of more than one type; reported by <c>Build()</c>.</summary>
    public List<string> Mismatches { get; } = [];

    public List<string> Select { get; } = [];
    public List<string> After { get; } = [];
    public string? Link { get; set; }
    public FragmentBind? Bind { get; set; }
    public List<KeyValuePair<string, string>> Filters { get; } = [];
    public int Take { get; set; } = StitchingLimits.DefaultTake;
}

/// <summary>Limits shared with the orchestration's loader (ComposedVocabulary) and the domains' read grammar.</summary>
public static class StitchingLimits
{
    /// <summary>Largest list the domains' read grammar accepts in one filter (ErpIntentSpec.MAX_IN, CrmIntentSpec.MaxIn).</summary>
    public const int MaxListValues = 50;

    /// <summary>Largest plan the stitcher runs (IntentStitcher.MAX_FRAGMENTS).</summary>
    public const int MaxFragments = 8;

    /// <summary>Rows a fragment reads when <c>Take</c> is not called.</summary>
    public const int DefaultTake = 100;
}
