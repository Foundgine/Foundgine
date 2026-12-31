using System.Text.Json;
using Foundgine.Core.Execution;

namespace Foundgine.Security.Tests.Security;

public sealed record DocumentArtifact(string Text);

/// <summary>
/// A test-only document-store adapter: it proves the contract does not take a SQL shape. It accepts a closed set
/// of stages, operators and keys; anything else is unprovable.
/// </summary>
public sealed class DocumentAccessInspector : IWriteArtifactInspector
{
    public string Dialect => "document-test";

    public ArtifactDigest Digest(object artifact) => new(((DocumentArtifact)artifact).Text, "");

    public ArtifactInspection Inspect(object artifact)
    {
        try
        {
            using var document = JsonDocument.Parse(((DocumentArtifact)artifact).Text);
            return new ArtifactInspection(new Reader().Read(document.RootElement), null);
        }
        catch (Unknown e)
        {
            return ArtifactInspection.Unprovable(e.Message);
        }
    }

    public WriteInspection InspectWrite(object artifact)
    {
        try
        {
            using var document = JsonDocument.Parse(((DocumentArtifact)artifact).Text);
            return new WriteInspection(new Reader().Write(document.RootElement), null);
        }
        catch (Unknown e)
        {
            return new WriteInspection(null, e.Message);
        }
    }

    private sealed class Unknown(string reason) : Exception(reason);

    private sealed class Reader
    {
        private readonly List<AccessScope> _scopes = [];
        private readonly Dictionary<string, int> _aliases = new(StringComparer.Ordinal);
        private readonly List<string> _objects = [];
        private readonly List<string> _functions = [];
        private readonly List<AccessOutput> _outputs = [];
        private bool _projected;

        private AccessOperand? _limit, _offset;

        public AccessDescription Read(JsonElement root)
        {
            var top = Keys(root, ["aggregate", "node", "pipeline"]);
            var node = top["node"].GetInt32();
            _aliases[""] = node;
            Pipeline(top["pipeline"], node, "", null, Text(top["aggregate"]), AccessJoin.Root, null, null);
            if (!_projected) throw new Unknown("document.no-projection");
            return new AccessDescription("read", _objects.Distinct().ToArray(), _functions, _scopes, _outputs, _limit, _offset);
        }

        private void Pipeline(JsonElement pipeline, int node, string path, int? parent, string collection,
            AccessJoin join, string? local, string? foreign)
        {
            _objects.Add(collection);
            var matches = new List<AccessPredicate>();
            var ordered = new List<AccessOrder>();
            var stages = pipeline.EnumerateArray().ToArray();
            for (var i = 0; i < stages.Length; i++)
            {
                if (_projected) throw new Unknown("document.stage-after-projection");
                var (name, body) = Single(stages[i]);
                switch (name)
                {
                    case "$match":
                        if (Predicate(body, node) is { } match) matches.Add(match);
                        break;
                    case "$sort":
                        if (_limit is not null || _offset is not null) throw new Unknown("document.paging");
                        ordered.AddRange(body.EnumerateObject().Select(x => new AccessOrder(Field(x.Name),
                            x.Value.GetInt32() switch
                            {
                                1 => false, -1 => true, _ => throw new Unknown("document.sort")
                            })));
                        break;
                    case "$limit" or "$skip":
                        if (parent is not null || _limit is not null || (name == "$skip" && _offset is not null))
                            throw new Unknown("document.paging");
                        var page = new AccessOperand("value", 0, AccessValue.Encode(body.GetInt32()));
                        if (name == "$limit") _limit = page;
                        else _offset = page;
                        break;
                    case "$lookup":
                        if (_limit is not null || _offset is not null) throw new Unknown("document.paging");
                        var lookup = Keys(body, ["from", "localField", "foreignField", "as", "pipeline"]);
                        if (++i == stages.Length) throw new Unknown("document.lookup-without-unwind");
                        var (next, unwindBody) = Single(stages[i]);
                        if (next != "$unwind") throw new Unknown("document.lookup-without-unwind");
                        var unwind = Keys(unwindBody, ["path", "preserveNullAndEmptyArrays"]);
                        var alias = Field(Text(lookup["as"]));
                        if (Text(unwind["path"]) != "$" + alias || !alias.StartsWith('n') ||
                            !int.TryParse(alias[1..], out var child))
                            throw new Unknown("document.alias");
                        var childPath = path + alias + ".";
                        _aliases[childPath] = child;
                        Pipeline(lookup["pipeline"], child, childPath, node, Text(lookup["from"]),
                            unwind["preserveNullAndEmptyArrays"].GetBoolean() ? AccessJoin.LeftOuter : AccessJoin.Inner,
                            Field(Text(lookup["localField"])), Field(Text(lookup["foreignField"])));
                        break;
                    case "$project" when parent is null:
                        Project(body);
                        break;
                    default:
                        throw new Unknown("document.stage");
                }
            }

            _scopes.Add(new AccessScope(node, parent, collection, join, local, foreign, And(matches), ordered));
        }

        private void Project(JsonElement body)
        {
            var excluded = false;
            foreach (var item in body.EnumerateObject())
            {
                if (item.Name == "_id" && item.Value.ValueKind == JsonValueKind.Number && item.Value.GetInt32() == 0)
                {
                    excluded = true;
                    continue;
                }

                var source = Text(item.Value);
                if (!source.StartsWith('$')) throw new Unknown("document.projection");
                var cut = source.LastIndexOf('.') + 1;
                var path = cut == 0 ? "" : source[1..cut];
                if (!_aliases.TryGetValue(path, out var node)) throw new Unknown("document.projection");
                _outputs.Add(new AccessOutput(item.Name, node, Field(source[(cut == 0 ? 1 : cut)..])));
            }

            // Without this the store returns the id whether or not it was asked for.
            if (!excluded) throw new Unknown("document.implicit-id");
            _projected = true;
        }

        public WriteDescription Write(JsonElement root)
        {
            var top = Keys(root, ["transaction", "operations"]);
            var steps = top["operations"].EnumerateArray().Select(Step).ToArray();
            return new WriteDescription(top["transaction"].GetBoolean(),
                steps.Select(x => x.Object).Distinct().ToArray(), _functions, steps);
        }

        private WriteStep Step(JsonElement op, int i)
        {
            var (verb, kind, required, optional) = op.TryGetProperty("insertOne", out _)
                ? ("insertOne", "create", new[] { "document" }, new[] { "validator", "returning" })
                : op.TryGetProperty("updateMany", out _)
                    ? ("updateMany", "update", new[] { "update" }, new[] { "filter", "validator", "returning" })
                    : op.TryGetProperty("deleteMany", out _)
                        ? ("deleteMany", "delete", Array.Empty<string>(), new[] { "filter", "returning" })
                        : op.TryGetProperty("upsertOne", out _)
                            ? ("upsertOne", "upsert", new[] { "key", "insert", "onMatch" },
                                new[] { "onMatchFilter", "validator", "returning" })
                            : throw new Unknown("document.operation");
            var keys = Keys(op, [verb, .. required], optional);

            var assignments = kind switch
            {
                "create" => Assignments(keys["document"]),
                "update" => Assignments(Keys(keys["update"], ["$set"])["$set"]),
                "upsert" => Assignments(keys["insert"]),
                _ => []
            };
            var onMatch = kind == "upsert" ? Assignments(Keys(keys["onMatch"], ["$set"])["$set"]) : [];
            var filter = kind == "upsert" ? "onMatchFilter" : "filter";

            return new WriteStep(kind, Text(keys[verb]), assignments, onMatch,
                keys.TryGetValue(filter, out var f) ? Predicate(f, i) : null,
                keys.TryGetValue("validator", out var v) ? Predicate(v, i) : null,
                keys.TryGetValue("key", out var k) ? Fields(k) : [],
                keys.TryGetValue("returning", out var r) ? Fields(r) : []);
        }

        private static string[] Fields(JsonElement array) =>
            array.EnumerateArray().Select(x => Field(Text(x))).ToArray();

        private static WriteAssignment[] Assignments(JsonElement document) => document.EnumerateObject()
            .Select(x => new WriteAssignment(Field(x.Name),
                x.Value.ValueKind == JsonValueKind.Object && x.Value.TryGetProperty("$result", out var result) &&
                Keys(x.Value, ["$result"]).Count == 1
                    ? new AccessOperand("result", result[0].GetInt32(), Field(Text(result[1])))
                    : new AccessOperand("value", 0, AccessValue.Encode(Scalar(x.Value)))))
            .ToArray();

        private AccessPredicate? Predicate(JsonElement expression, int node)
        {
            var (name, body) = Single(expression);
            if (name is "$where" or "$expr" or "$function")
            {
                _functions.Add(name);
                return null;
            }

            if (name is "$and" or "$or")
            {
                var parts = body.EnumerateArray().Select(x => Predicate(x, node)).ToArray();
                if (parts.Length == 0 || parts.Any(x => x is null)) throw new Unknown("document.group");
                return new AccessPredicate(name[1..], parts!);
            }

            var column = new AccessOperand("column", node, Field(name));
            var (op, value) = Single(body);
            switch (op)
            {
                case "$eq" or "$gt" or "$gte" or "$lt" or "$lte":
                    return new AccessPredicate(op[1..], [], column, Operand(value));
                case "$in":
                    var items = value.EnumerateArray().Select(Scalar).ToArray();
                    if (items.Contains(null)) throw new Unknown("document.in-null");
                    return new AccessPredicate("in", [], column,
                        new AccessOperand("value", 0, AccessValue.Encode(items)));
                // "Present and different". $ne alone also matches a missing field, which SQL-like <> does not.
                case "$nin" when value.GetArrayLength() == 2 && value[1].ValueKind == JsonValueKind.Null:
                    return new AccessPredicate("neq", [], column, Operand(value[0]));
                default:
                    throw new Unknown("document.operator");
            }
        }

        private static AccessOperand Operand(JsonElement value) => value.ValueKind == JsonValueKind.Object
            ? new AccessOperand("context", 0, Text(Keys(value, ["$context"])["$context"]))
            : new AccessOperand("value", 0, AccessValue.Encode(Scalar(value)));

        private static object? Scalar(JsonElement value) => value.ValueKind switch
        {
            JsonValueKind.String => value.GetString(),
            JsonValueKind.Number when value.TryGetInt64(out var n) => n,
            JsonValueKind.True => true,
            JsonValueKind.False => false,
            JsonValueKind.Null => null,
            _ => throw new Unknown("document.value")
        };

        private static AccessPredicate? And(List<AccessPredicate> parts) =>
            parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };

        private static string Text(JsonElement e) =>
            e.ValueKind == JsonValueKind.String ? e.GetString()! : throw new Unknown("document.text");

        private static string Field(string name) =>
            name.Length > 0 && !name.Contains('.') && !name.StartsWith('$') ? name : throw new Unknown("document.field");

        private static (string, JsonElement) Single(JsonElement e)
        {
            var all = e.EnumerateObject().ToArray();
            return all.Length == 1 ? (all[0].Name, all[0].Value) : throw new Unknown("document.shape");
        }

        // Exactly these keys, each once.
        private static Dictionary<string, JsonElement> Keys(JsonElement e, string[] required, string[]? optional = null)
        {
            var result = new Dictionary<string, JsonElement>(StringComparer.Ordinal);
            foreach (var item in e.EnumerateObject())
                if (!(required.Contains(item.Name) || optional?.Contains(item.Name) == true) ||
                    !result.TryAdd(item.Name, item.Value))
                    throw new Unknown("document.key");
            return required.All(result.ContainsKey) ? result : throw new Unknown("document.key");
        }
    }
}
