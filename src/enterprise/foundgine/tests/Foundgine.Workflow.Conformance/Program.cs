using System.Globalization;
using Foundgine.Workflow;

// dotnet run --project foundgine/tests/Foundgine.Workflow.Conformance -- foundgine/conformance/workflow-stitching.v1.json
// A case passes when the canonical JSON of what this implementation produced equals the canonical JSON of the fixture's
// expectation. The Java runner does the same with the same fixture, so a pass on both means the two behave alike.
var path = args.Length > 0 ? args[0] : "foundgine/conformance/workflow-stitching.v1.json";
var root = Map(WorkflowJson.Parse(File.ReadAllText(path)));
if (!Equals(root["schema"], "foundgine.workflow-stitching-conformance.v1")) throw new InvalidOperationException("Not a conformance fixture.");
var model = WorkflowModelJson.FromValue(root["model"]);

var passed = 0;
var failed = 0;
foreach (var c in Cases("planCases")) Check("plan: ", c, () => PlanCase(c));
foreach (var c in Cases("stitchCases")) Check("stitch: ", c, () => StitchCase(c));
foreach (var c in Cases("modelCases")) Check("model: ", c, () => ModelCase(c));
foreach (var c in Cases("vocabularyCases")) Check("vocabulary: ", c, () => VocabularyCase(c));

// Optional: real documents after the fixture. Each prints a SHA-256 of what was read; the Java runner prints the same
// line for the same file, so scripts/workflow-conformance.sh can compare them.
foreach (var file in args.Skip(1)) LoadFile(file);

Console.WriteLine($"{passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;

void LoadFile(string file)
{
    var name = Path.GetFileName(file);
    try
    {
        var text = File.ReadAllText(file);
        var doc = Map(WorkflowJson.Parse(text));
        object value = doc.GetValueOrDefault("schema") switch
        {
            WorkflowModelJson.Schema => WorkflowModelJson.ToValue(WorkflowModelJson.FromValue(doc)),
            VocabularyContract.Schema => WorkflowModelJson.DomainToValue(VocabularyContract.Read(text, (string)doc["domain"]!)),
            _ => throw new StitchingException("Unknown schema.")
        };
        var sha = System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(WorkflowJson.Canonical(value)));
        Console.WriteLine("LOADED " + name + " " + Convert.ToHexString(sha).ToLowerInvariant());
        passed++;
    }
    catch (StitchingException e)
    {
        failed++;
        Console.WriteLine("FAIL load " + name + ": " + e.Message);
    }
}

void Check(string kind, Dictionary<string, object?> c, Func<object> run)
{
    var name = kind + c["name"];
    string actual;
    try { actual = WorkflowJson.Canonical(run()); }
    catch (Exception e) { actual = "CRASH " + e.GetType().Name + ": " + e.Message; }
    var expected = WorkflowJson.Canonical(c["expect"]);
    if (actual == expected) { passed++; Console.WriteLine("PASS " + name); }
    else
    {
        failed++;
        Console.WriteLine("FAIL " + name + "\n  expected: " + expected + "\n  actual:   " + actual);
    }
}

// ---- a plan: the graph, or the error ----
object PlanCase(Dictionary<string, object?> c)
{
    var o = new Dictionary<string, object?>();
    try { o["graph"] = Build(Map(c["plan"])).Nodes.Select(n => NodeValue(n)).ToArray(); }
    catch (StitchingException e) { o["error"] = e.Message; }
    return o;
}

ExecutionGraph Build(Dictionary<string, object?> plan)
{
    var start = Map(plan["from"]);
    var b = model.From((string)start["domain"]!, (string)start["entity"]!);
    foreach (var s in Arr(plan["steps"]))
    {
        var step = Map(s);
        if (step.TryGetValue("select", out var selectValue)) b.Select(Arr(selectValue).Select(x => (string)x!).ToArray());
        else if (step.TryGetValue("where", out var whereValue))
        {
            var w = Map(whereValue);
            // An IN filter is an array here, a List in Java.
            b.Where((string)w["field"]!, w["value"] is List<object?> many ? many.ToArray() : w["value"]!);
        }
        else if (step.TryGetValue("take", out var takeValue)) b.Take(decimal.ToInt32((decimal)takeValue!));
        else if (step.TryGetValue("include", out var includeValue)) b.Include((string)includeValue!);
        else if (step.TryGetValue("thenInclude", out var thenValue)) b.ThenInclude((string)thenValue!);
        else throw new InvalidOperationException("Unknown plan step " + string.Join(",", step.Keys));
    }
    return b.Build();
}

Dictionary<string, object?> NodeValue(GraphNode n) => new()
{
    ["id"] = n.Id,
    ["domain"] = n.Domain,
    ["entity"] = n.Entity.Name,
    ["parentId"] = n.ParentId,
    ["link"] = n.Link?.Name,
    ["select"] = n.Select,
    ["where"] = n.Where.Select(w => new Dictionary<string, object?> { ["field"] = w.Key, ["value"] = w.Value }).ToArray(),
    ["take"] = n.Take
};

// ---- a stitch: every wave of reads, then the result or the error ----
object StitchCase(Dictionary<string, object?> c)
{
    var o = new Dictionary<string, object?>();
    var waves = new List<object?>();
    o["reads"] = waves;
    var responses = Arr(c["responses"]);
    try
    {
        var session = new StitchSession(model, Build(Map(c["plan"])));
        for (var round = 0; ; round++)
        {
            var next = session.Next();
            if (next.Count == 0) break;
            waves.Add(next.Select(x => ReadValue(x)).ToArray());
            if (round >= responses.Count) break;
            foreach (var r in Arr(responses[round]))
            {
                var resp = Map(r);
                var nodeId = (string)resp["nodeId"]!;
                var readId = resp.TryGetValue("read", out var rid) ? (string)rid! : nodeId;
                var read = next.FirstOrDefault(x => x.NodeId == readId)
                           ?? throw new InvalidOperationException("Fixture answers unknown read " + readId);
                session.Accept(read, new DomainReadResponse(nodeId, Rows(resp)));
            }
        }
        var result = session.Result();
        o["result"] = new Dictionary<string, object?> { ["rows"] = result.Rows, ["truncated"] = result.Truncated };
    }
    catch (StitchingException e) { o["error"] = e.Message; }
    return o;
}

Dictionary<string, object?> ReadValue(DomainRead r) => new()
{
    ["nodeId"] = r.NodeId,
    ["domain"] = r.Domain,
    ["taskQueue"] = r.TaskQueue,
    ["intent"] = r.ToIntent()
};

List<IReadOnlyDictionary<string, object?>> Rows(Dictionary<string, object?> resp)
{
    var rows = new List<IReadOnlyDictionary<string, object?>>();
    foreach (var r in Arr(resp["rows"])) rows.Add(Map(r));
    if (resp.TryGetValue("generate", out var generate))
    {
        var g = Map(generate);
        var count = decimal.ToInt32((decimal)g["count"]!);
        for (var i = 1; i <= count; i++)
        {
            var row = new Dictionary<string, object?>(Map(g["row"]));
            row[(string)g["field"]!] = (string)g["prefix"]! + i.ToString(CultureInfo.InvariantCulture);
            rows.Add(row);
        }
    }
    return rows;
}

// ---- a model document ----
object ModelCase(Dictionary<string, object?> c)
{
    var o = new Dictionary<string, object?>();
    try
    {
        var m = WorkflowModelJson.FromValue(c["model"]);
        if (Map(c["expect"]).ContainsKey("roundTrip"))
            o["roundTrip"] = WorkflowJson.Canonical(WorkflowModelJson.ToValue(m)) == WorkflowJson.Canonical(c["model"]);
    }
    catch (StitchingException e) { o["error"] = e.Message; }
    return o;
}

// ---- a published vocabulary ----
object VocabularyCase(Dictionary<string, object?> c)
{
    var o = new Dictionary<string, object?>();
    try
    {
        var meta = VocabularyContract.Read(WorkflowJson.Canonical(c["vocabulary"]), (string)c["expectedDomain"]!);
        o["metadata"] = WorkflowModelJson.DomainToValue(meta);
    }
    catch (StitchingException e) { o["error"] = e.Message; }
    return o;
}

// ---- fixture access ----
static Dictionary<string, object?> Map(object? o) => (Dictionary<string, object?>)o!;
static List<object?> Arr(object? o) => (List<object?>)o!;
IEnumerable<Dictionary<string, object?>> Cases(string name) => Arr(root[name]).Select(Map);
