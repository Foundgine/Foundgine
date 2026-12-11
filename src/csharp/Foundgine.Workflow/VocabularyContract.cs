using static Foundgine.Workflow.JsonShape;

namespace Foundgine.Workflow;

/// <summary>Reads a domain's published vocabulary (<c>foundgine.semantic-vocabulary.v1</c>), for domains whose Foundgine model is not C#. VocabularyContract.java reads the same document the same way.</summary>
public static class VocabularyContract
{
    public const string Schema = "foundgine.semantic-vocabulary.v1";

    public static WorkflowDomainMetadata Read(string json, string expectedDomain)
    {
        if (WorkflowJson.Parse(json) is not IReadOnlyDictionary<string, object?> root) throw new StitchingException($"Not a {Schema} document.");
        if (!Equals(root.GetValueOrDefault("schema"), Schema)) throw new StitchingException($"Not a {Schema} document.");
        var domain = Str(root, "domain");
        if (!string.Equals(domain, expectedDomain, StringComparison.Ordinal))
            throw new StitchingException($"Vocabulary is for domain '{domain}', expected '{expectedDomain}'.");

        var entities = new List<WorkflowEntity>();
        foreach (var item in Arr(root, "entities"))
        {
            var e = Obj(item, "An entity");
            var aliases = Arr(e, "aliases").Select(a =>
            {
                var m = Obj(a, "An alias");
                return new WorkflowAlias(Str(m, "alias"), Integer(m, "weight"));
            }).ToArray();
            var relationships = Arr(e, "relationships").Select(r =>
            {
                var m = Obj(r, "A relationship");
                return new WorkflowRelationship(Str(m, "name"), Str(m, "target"), NullableStr(m, "sourceField"), NullableStr(m, "targetField"),
                    ReadCardinality(m.GetValueOrDefault("cardinality")));
            }).ToArray();
            entities.Add(new WorkflowEntity(
                Str(e, "name"), Bool(e, "readable"), Str(e, "key"),
                Strings(e, "fields", true), Strings(e, "internalFields", true), aliases, relationships, [], false));
        }

        return new WorkflowDomainMetadata(domain, domain, Str(root, "tenantField"), entities);
    }

    private static Cardinality ReadCardinality(object? value) => value switch
    {
        "MANY" => Cardinality.Many,
        "ONE" => Cardinality.One,
        _ => throw new StitchingException("Cardinality must be \"ONE\" or \"MANY\".")
    };
}
