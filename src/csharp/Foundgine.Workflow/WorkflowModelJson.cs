using static Foundgine.Workflow.JsonShape;

namespace Foundgine.Workflow;

/// <summary>
/// The model as JSON (<c>foundgine.workflow-model.v1</c>), so a model compiled in one language is read in the other:
/// this library's generator can emit it and a Java workflow load it. Reading composes (and so validates) the model.
/// The Java counterpart is WorkflowModelJson.java.
/// </summary>
public static class WorkflowModelJson
{
    public const string Schema = "foundgine.workflow-model.v1";

    public static WorkflowModel Read(string json) => FromValue(WorkflowJson.Parse(json));

    public static WorkflowModel FromValue(object? value)
    {
        if (value is not IReadOnlyDictionary<string, object?>) throw new StitchingException($"Not a {Schema} document.");
        var root = Obj(value, "The document");
        if (!Equals(root.GetValueOrDefault("schema"), Schema)) throw new StitchingException($"Not a {Schema} document.");
        var domains = Arr(root, "domains").Select(d => ReadDomain(Obj(d, "A domain"))).ToArray();
        var links = Arr(root, "links").Select(l => ReadLink(Obj(l, "A link"))).ToArray();
        return WorkflowModel.Compose(domains, links);
    }

    public static WorkflowDomainMetadata ReadDomain(IReadOnlyDictionary<string, object?> d)
    {
        var entities = new List<WorkflowEntity>();
        foreach (var item in Arr(d, "entities"))
        {
            var e = Obj(item, "An entity");
            var aliases = Optional(e, "aliases").Select(a =>
            {
                var m = Obj(a, "An alias");
                return new WorkflowAlias(Str(m, "alias"), Integer(m, "weight"));
            }).ToArray();
            var relationships = Optional(e, "relationships").Select(r =>
            {
                var m = Obj(r, "A relationship");
                return new WorkflowRelationship(Str(m, "name"), Str(m, "target"), NullableStr(m, "sourceField"),
                    NullableStr(m, "targetField"), ReadCardinality(m.GetValueOrDefault("cardinality")));
            }).ToArray();
            var scopes = Optional(e, "scopes").Select(s =>
            {
                var m = Obj(s, "A scope");
                return new WorkflowScope(Str(m, "claim"), Str(m, "field"));
            }).ToArray();
            entities.Add(new WorkflowEntity(Str(e, "name"), Bool(e, "readable"), Str(e, "key"), Strings(e, "fields", true),
                Strings(e, "internalFields", false), aliases, relationships, scopes, e.GetValueOrDefault("nestedOnly") is true));
        }
        return new WorkflowDomainMetadata(Str(d, "domain"), Str(d, "taskQueue"), Str(d, "tenantField"), entities);
    }

    public static WorkflowLink ReadLink(IReadOnlyDictionary<string, object?> l) =>
        new(Str(l, "name"), Str(l, "fromDomain"), Str(l, "fromEntity"), Str(l, "fromField"),
            Str(l, "toDomain"), Str(l, "toEntity"), Str(l, "toField"), ReadCardinality(l.GetValueOrDefault("cardinality")));

    /// <summary>Domains and declared links as plain dictionaries and lists; <see cref="WorkflowJson.Canonical"/> turns them into the canonical text.</summary>
    public static Dictionary<string, object?> ToValue(WorkflowModel model) => new()
    {
        ["schema"] = Schema,
        ["domains"] = model.Domains.Select(d => DomainToValue(d)).ToArray(),
        ["links"] = model.DeclaredLinks.Select(l => LinkToValue(l)).ToArray()
    };

    public static Dictionary<string, object?> DomainToValue(WorkflowDomainMetadata d) => new()
    {
        ["domain"] = d.Domain,
        ["taskQueue"] = d.TaskQueue,
        ["tenantField"] = d.TenantField,
        ["entities"] = d.Entities.Select(e => new Dictionary<string, object?>
        {
            ["name"] = e.Name,
            ["readable"] = e.Readable,
            ["key"] = e.Key,
            ["fields"] = e.Fields,
            ["internalFields"] = e.InternalFields,
            ["aliases"] = e.Aliases.Select(a => new Dictionary<string, object?> { ["alias"] = a.Alias, ["weight"] = a.Weight }).ToArray(),
            ["relationships"] = e.Relationships.Select(r => new Dictionary<string, object?>
            {
                ["name"] = r.Name,
                ["target"] = r.Target,
                ["sourceField"] = r.SourceField,
                ["targetField"] = r.TargetField,
                ["cardinality"] = CardinalityName(r.Cardinality)
            }).ToArray(),
            ["scopes"] = e.Scopes.Select(s => new Dictionary<string, object?> { ["claim"] = s.Claim, ["field"] = s.Field }).ToArray(),
            ["nestedOnly"] = e.NestedOnly
        }).ToArray()
    };

    public static Dictionary<string, object?> LinkToValue(WorkflowLink l) => new()
    {
        ["name"] = l.Name,
        ["fromDomain"] = l.FromDomain,
        ["fromEntity"] = l.FromEntity,
        ["fromField"] = l.FromField,
        ["toDomain"] = l.ToDomain,
        ["toEntity"] = l.ToEntity,
        ["toField"] = l.ToField,
        ["cardinality"] = CardinalityName(l.Cardinality)
    };

    private static string CardinalityName(Cardinality c) => c == Cardinality.Many ? "MANY" : "ONE";

    private static Cardinality ReadCardinality(object? v) => v switch
    {
        "MANY" => Cardinality.Many,
        "ONE" => Cardinality.One,
        _ => throw new StitchingException("Cardinality must be \"ONE\" or \"MANY\".")
    };
}
