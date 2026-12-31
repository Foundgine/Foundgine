using System.Text.Json;
using System.Text.Json.Nodes;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Runs the cases shared with Java (src/conformance/access-verifier-vectors.json).</summary>
public sealed class AccessVerifierConformanceTests
{
    private static readonly JsonElement Vectors = Load();

    public static TheoryData<string, string> Cases()
    {
        var data = new TheoryData<string, string>();
        foreach (var item in Vectors.GetProperty("cases").EnumerateArray())
            data.Add(item.GetProperty("name").GetString()!, item.GetProperty("expected").GetString()!);
        return data;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void The_gate_reaches_the_shared_verdict(string name, string expected)
    {
        var item = Case(name);
        var gate = Gate(item);
        var artifact = new Artifact(item.GetProperty("description").GetRawText());

        if (expected != "approved")
        {
            Assert.Equal(expected,
                Assert.Throws<AccessRejectedException>(() => gate.Approve("test", Manifest(), artifact, Approved())).Code);
            return;
        }

        var approval = gate.Approve("test", Manifest(), artifact, Approved());
        gate.EnsureApproved(approval, Manifest(), artifact, Approved());
    }

    public static TheoryData<string> DispatchCases()
    {
        var data = new TheoryData<string>();
        foreach (var item in Vectors.GetProperty("dispatch").EnumerateArray())
            data.Add(item.GetProperty("name").GetString()!);
        return data;
    }

    [Theory]
    [MemberData(nameof(DispatchCases))]
    public void Dispatch_compares_the_context_bound_values(string name)
    {
        var item = Vectors.GetProperty("dispatch").EnumerateArray().First(x => Text(x, "name") == name);
        int? Page(string key) => item.GetProperty(key) is { ValueKind: JsonValueKind.Number } n ? n.GetInt32() : null;
        var (limit, offset) = (Page("limit"), Page("offset"));

        var node = JsonNode.Parse(Case("matching description").GetProperty("description").GetRawText())!;
        node["limit"] = Bound(ExecutionContextKeys.PaginationLimit);
        if (offset is not null) node["offset"] = Bound(ExecutionContextKeys.PaginationOffset);
        var artifact = new Artifact(node.ToJsonString());
        var manifest = Manifest(limit: limit, offset: offset);
        var gate = Gate(Case("matching description"));
        var approval = gate.Approve("test", manifest, artifact, Approved());

        var context = new Foundgine.Core.Execution.ExecutionContext(
            item.GetProperty("values").EnumerateObject().ToDictionary(x => x.Name, x => Value(x.Value)));
        var expected = item.GetProperty("expected").GetString()!;
        if (expected == "approved")
            gate.EnsureApproved(approval, manifest, artifact, context);
        else
            Code(expected, () => gate.EnsureApproved(approval, manifest, artifact, context));
        // Without a context nothing can be compared.
        Code("access.page.mismatch", () => gate.EnsureApproved(approval, manifest, artifact));
    }

    [Fact]
    public void Approval_needs_every_context_value_the_artifact_binds()
    {
        var item = Case("matching description");
        var artifact = new Artifact(item.GetProperty("description").GetRawText());
        Code("access.context.missing", () => Gate(item).Approve("test", Manifest(), artifact));
        Code("access.context.unsupported", () => Gate(item).Approve("test", Manifest(), artifact,
            Tenant(new List<int> { 7 })));
    }

    [Fact]
    public void The_returned_context_does_not_follow_the_callers_values()
    {
        var item = Case("matching description");
        var gate = Gate(item);
        var artifact = new Artifact(item.GetProperty("description").GetRawText());
        var values = new Dictionary<string, object?> { ["context.TenantId"] = 7 };
        var context = new Foundgine.Core.Execution.ExecutionContext(values);
        var approval = gate.Approve("test", Manifest(), artifact, context);

        var checkedContext = gate.EnsureApproved(approval, Manifest(), artifact, context);
        values["context.TenantId"] = 8;

        Assert.Equal(7, checkedContext.EffectiveValues["context.TenantId"]);
        Assert.Throws<NotSupportedException>(() =>
            ((IDictionary<string, object?>)checkedContext.EffectiveValues)["context.TenantId"] = 8);
        Code("access.context.mismatch", () => gate.EnsureApproved(approval, Manifest(), artifact, context));
    }

    private static Foundgine.Core.Execution.ExecutionContext Tenant(object? id) =>
        new(new Dictionary<string, object?> { ["context.TenantId"] = id });

    private static Foundgine.Core.Execution.ExecutionContext Approved() =>
        new(Vectors.GetProperty("approvalContext").EnumerateObject()
            .ToDictionary(x => x.Name, x => Value(x.Value)));

    private static JsonObject Bound(string key) => new() { ["kind"] = "context", ["node"] = 0, ["text"] = key };

    private static object? Value(JsonElement v) => v.ValueKind == JsonValueKind.Null
        ? null
        : v.ValueKind == JsonValueKind.String
        ? v.GetString()
        : v.TryGetInt32(out var i) ? (object)i : v.GetDouble();

    [Fact]
    public void An_approval_covers_one_gate_artifact_and_authority()
    {
        var item = Case("matching description");
        var gate = Gate(item);
        var artifact = new Artifact(item.GetProperty("description").GetRawText());
        var approval = gate.Approve("test", Manifest(), artifact, Approved());

        // A provider that builds its own gate cannot get its approval past the host's.
        Code("access.approval.foreign", () => Gate(item).EnsureApproved(approval, Manifest(), artifact));
        Code("access.approval.mismatch", () => gate.EnsureApproved(approval, Manifest("other"), artifact));
        artifact.Text += " ";
        Code("access.approval.mismatch", () => gate.EnsureApproved(approval, Manifest(), artifact));
        Code("access.inspector.missing", () => gate.Approve("unregistered", Manifest(), artifact));
        Code("access.unprovable",
            () => gate.Approve("test", Manifest(), new Artifact("not a description"), Approved()));
    }

    private static void Code(string expected, Action action) =>
        Assert.Equal(expected, Assert.Throws<AccessRejectedException>(action).Code);

    private sealed class Artifact(string text)
    {
        public string Text { get; set; } = text;
    }

    private sealed class Inspector : IArtifactInspector
    {
        public string Dialect => "test";
        public ArtifactDigest Digest(object artifact) => new(((Artifact)artifact).Text, "");

        public ArtifactInspection Inspect(object artifact)
        {
            using var document = JsonDocument.Parse(((Artifact)artifact).Text);
            return new ArtifactInspection(Description(document.RootElement), null);
        }
    }

    private static AccessGate Gate(JsonElement item)
    {
        var capabilities = Enum.GetValues<AccessGuarantee>().ToDictionary(x => x, _ => CapabilityLevel.Verified);
        if (item.TryGetProperty("capabilities", out var changes))
            foreach (var change in changes.EnumerateObject())
                capabilities[Enum.Parse<AccessGuarantee>(change.Name, true)] =
                    Enum.Parse<CapabilityLevel>(change.Value.GetString()!, true);
        var accepted = item.TryGetProperty("accept", out var list)
            ? list.EnumerateArray().Select(x => Enum.Parse<AccessGuarantee>(x.GetString()!, true)).ToHashSet()
            : [];
        return new AccessGate([new ProviderRegistration("test", new Inspector(), capabilities, Binding(), accepted)]);
    }

    private static StorageBinding Binding()
    {
        var binding = Vectors.GetProperty("binding");
        return new StorageBinding(
            binding.GetProperty("entities").EnumerateArray().Select(e => new StorageEntity(
                new EntityId(e.GetProperty("entity").GetUInt64()), Text(e, "object")!,
                e.GetProperty("columns").EnumerateArray().Select(c =>
                    new StorageColumn(new FieldId(c[0].GetUInt64()), c[1].GetString()!, c[2].GetString()!)).ToArray()))
                .ToArray(),
            binding.GetProperty("relationships").EnumerateArray().Select(r => new StorageRelationship(
                new RelationshipId(r.GetProperty("relationship").GetUInt64()), Text(r, "parentColumn")!,
                Text(r, "childColumn")!, r.GetProperty("optional").GetBoolean())).ToArray());
    }

    private static ExecutionManifest Manifest(string authorization = "test-authorization", int? limit = null,
        int? offset = null)
    {
        var rule = AuthorizationPredicate.Equal(
            AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
            AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));
        var filter = new SemanticAndFilter([
            new SemanticFieldFilter(new FieldId(13), SemanticFilterOperator.Eq, "open"),
            new SemanticFieldFilter(new FieldId(14), SemanticFilterOperator.Gt, 5)
        ]);
        var child = new ExecutionIRNode(2, ExecutionOperation.Traverse, new EntityId(2), [new FieldId(21)],
            new RelationshipId(7), null, [], null, rule);
        var root = new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(1), [new FieldId(11)],
            null, null, [child], new SemanticQueryOptions(filter,
                [new SemanticOrderTerm(new FieldId(11), SemanticSortDirection.Asc)], limit, offset), rule);
        return ExecutionManifest.From(new ExecutionIR(root, [],
            new SemanticPlanAuthorizationBinding("test-contract", authorization)));
    }

    private static AccessDescription Description(JsonElement d) => new(
        Text(d, "operation")!,
        Strings(d, "objects"),
        Strings(d, "functions"),
        d.GetProperty("scopes").EnumerateArray().Select(s => new AccessScope(
            s.GetProperty("node").GetInt32(),
            s.GetProperty("parent").ValueKind == JsonValueKind.Null ? null : s.GetProperty("parent").GetInt32(),
            Text(s, "object")!,
            Enum.Parse<AccessJoin>(Text(s, "join")!.Replace("-", ""), true),
            Text(s, "parentColumn"),
            Text(s, "childColumn"),
            Predicate(s.GetProperty("predicate")),
            s.GetProperty("orderedBy").EnumerateArray().Select(o =>
                new AccessOrder(Text(o, "column")!, o.GetProperty("descending").GetBoolean())).ToArray())).ToArray(),
        d.GetProperty("outputs").EnumerateArray().Select(o =>
            new AccessOutput(Text(o, "name")!, o.GetProperty("node").GetInt32(), Text(o, "column")!)).ToArray(),
        d.TryGetProperty("limit", out var limit)
            ? new AccessOperand(Text(limit, "kind")!, 0, Text(limit, "text")!)
            : null,
        d.TryGetProperty("offset", out var offset)
            ? new AccessOperand(Text(offset, "kind")!, 0, Text(offset, "text")!)
            : null);

    private static AccessPredicate? Predicate(JsonElement p) => p.ValueKind == JsonValueKind.Null
        ? null
        : new AccessPredicate(Text(p, "kind")!,
            p.TryGetProperty("children", out var children)
                ? children.EnumerateArray().Select(x => Predicate(x)!).ToArray()
                : [],
            Operand(p, "left"), Operand(p, "right"));

    private static AccessOperand? Operand(JsonElement p, string name) => p.TryGetProperty(name, out var o)
        ? new AccessOperand(Text(o, "kind")!, o.GetProperty("node").GetInt32(), Text(o, "text")!)
        : null;

    private static string? Text(JsonElement e, string name) =>
        e.TryGetProperty(name, out var v) ? v.GetString() : null;

    private static string[] Strings(JsonElement e, string name) =>
        e.GetProperty(name).EnumerateArray().Select(x => x.GetString()!).ToArray();

    private static JsonElement Case(string name) =>
        Vectors.GetProperty("cases").EnumerateArray().First(x => Text(x, "name") == name);

    private static JsonElement Load()
    {
        using var stream = typeof(AccessVerifierConformanceTests).Assembly.GetManifestResourceStream(
            "Foundgine.Security.Tests.access-verifier-vectors.json")!;
        using var document = JsonDocument.Parse(stream);
        return document.RootElement.Clone();
    }
}
