using static Foundgine.Workflow.JsonShape;

namespace Foundgine.Workflow;

/// <summary>Reads orchestration references from foundgine.semantic-composition.v1. Domain-local links are deliberately
/// omitted here: VocabularyContract supplies those from the domain's own relationship metadata.</summary>
public static class WorkflowCompositionContract
{
    public const string Schema = "foundgine.semantic-composition.v1";

    public static IReadOnlyList<WorkflowLink> ReadCrossDomainLinks(string json)
    {
        var root = Obj(WorkflowJson.Parse(json), "The composition");
        RequireSchema(root);
        var links = new List<WorkflowLink>();
        foreach (var item in Arr(root, "links"))
        {
            var link = Obj(item, "A composition link");
            var from = Obj(link.GetValueOrDefault("from"), "A link's from endpoint");
            var to = Obj(link.GetValueOrDefault("to"), "A link's to endpoint");
            var fromDomain = Str(from, "domain");
            var toDomain = Str(to, "domain");
            if (fromDomain == toDomain)
                throw new StitchingException($"Composition link '{Str(link, "name")}' is intra-domain; declare it in relationships.yaml.");
            var cardinality = Str(link, "cardinality");
            links.Add(new WorkflowLink(Str(link, "name"), fromDomain, Str(from, "entity"), Str(from, "field"),
                toDomain, Str(to, "entity"), Str(to, "field"), ParseCardinality(cardinality)));
        }
        return links;
    }

    public static WorkflowConceptDefinition ReadConcept(string json, string name)
    {
        var root = Obj(WorkflowJson.Parse(json), "The composition");
        RequireSchema(root);
        var item = Arr(root, "concepts").Select(x => Obj(x, "A concept"))
            .SingleOrDefault(x => Str(x, "name") == name)
            ?? throw new StitchingException($"The composition has no concept '{name}'.");
        var subject = Obj(item.GetValueOrDefault("subject"), "A concept subject");
        var fragments = new List<WorkflowPlanFragment>();
        foreach (var value in Arr(item, "fragments"))
        {
            var f = Obj(value, "A concept fragment");
            var filters = f.TryGetValue("filters", out var raw) && raw is not null
                ? Obj(raw, "Fragment filters") : new Dictionary<string, object?>();
            fragments.Add(new WorkflowPlanFragment(Str(f, "id"), Str(f, "domain"), Str(f, "entity"),
                Strings(f, "select", true), Strings(f, "after", false), NullableStr(f, "link"),
                filters.ToDictionary(x => x.Key, x => x.Value), Integer(f, "take")));
        }
        return new WorkflowConceptDefinition(name, Str(subject, "domain"), Str(subject, "entity"),
            Str(subject, "field"), Str(subject, "selectedBy"), fragments);
    }

    private static void RequireSchema(IReadOnlyDictionary<string, object?> root)
    {
        if (Str(root, "schema") != Schema) throw new StitchingException($"Not a {Schema} document.");
    }

    private static Cardinality ParseCardinality(string value) => value switch
    {
        "ONE" => Cardinality.One,
        "MANY" => Cardinality.Many,
        _ => throw new StitchingException($"Unknown relationship cardinality '{value}'.")
    };
}
