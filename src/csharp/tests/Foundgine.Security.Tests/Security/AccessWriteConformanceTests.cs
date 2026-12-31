using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Runs the write cases shared with Java (src/conformance/access-write-vectors.json).</summary>
public sealed class AccessWriteConformanceTests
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
    public void The_gate_reaches_the_shared_write_verdict(string name, string expected)
    {
        var item = Case(name);
        var gate = Gate(item);
        var artifact = new Artifact(item.GetProperty("description").GetRawText());
        var manifest = Manifest(Text(item, "batch"));

        if (expected != "approved")
        {
            Code(expected, () => gate.ApproveWrite("test", manifest, artifact, Tenant(7)));
            return;
        }

        var approval = gate.ApproveWrite("test", manifest, artifact, Tenant(7));
        gate.EnsureApproved(approval, manifest, artifact, Tenant(7));
        Code("access.context.mismatch", () => gate.EnsureApproved(approval, manifest, artifact, Tenant(8)));
        Code("access.context.mismatch", () => gate.EnsureApproved(approval, manifest, artifact));
        Code("access.context.missing", () => gate.ApproveWrite("test", manifest, artifact));
    }

    [Fact]
    public void The_manifest_has_the_same_fingerprint_in_both_languages() =>
        Assert.Equal(Text(Vectors, "manifestFingerprint"), Manifest().Fingerprint);

    [Fact]
    public void A_write_approval_covers_one_gate_artifact_and_authority()
    {
        var item = Case("matching description");
        var gate = Gate(item);
        var artifact = new Artifact(item.GetProperty("description").GetRawText());
        var approval = gate.ApproveWrite("test", Manifest(), artifact, Tenant(7));

        Code("access.approval.foreign", () => Gate(item).EnsureApproved(approval, Manifest(), artifact));
        Code("access.approval.mismatch",
            () => gate.EnsureApproved(approval, Manifest(authorization: "other"), artifact));
        artifact.Text += " ";
        Code("access.approval.mismatch", () => gate.EnsureApproved(approval, Manifest(), artifact));
        Code("access.unprovable", () => gate.ApproveWrite("test", Manifest(), new Artifact("not a description")));
    }

    [Fact]
    public void A_manifest_needs_row_rules_and_consistent_dependencies()
    {
        var binding = new SemanticPlanAuthorizationBinding("test-contract", "test-authorization");
        var ir = Ir(null);
        var unauthorized = ir with
        {
            Operations = ir.Operations.Select(x => x with { RowRules = null }).ToArray()
        };
        Assert.Throws<InvalidOperationException>(() => MutationManifest.From(unauthorized, binding));
        Assert.Throws<InvalidOperationException>(() =>
            MutationManifest.From(ir with { Dependencies = [] }, binding));
    }

    private static Foundgine.Core.Execution.ExecutionContext Tenant(int id) =>
        new(new Dictionary<string, object?> { ["context.TenantId"] = id });

    private static void Code(string expected, Action action) =>
        Assert.Equal(expected, Assert.Throws<AccessRejectedException>(action).Code);

    private sealed class Artifact(string text)
    {
        public string Text { get; set; } = text;
    }

    private sealed class Inspector : IWriteArtifactInspector
    {
        public string Dialect => "test";
        public ArtifactDigest Digest(object artifact) => new(((Artifact)artifact).Text, "");
        public ArtifactInspection Inspect(object artifact) => ArtifactInspection.Unprovable("write-only");

        public WriteInspection InspectWrite(object artifact)
        {
            using var document = JsonDocument.Parse(((Artifact)artifact).Text);
            return new WriteInspection(Description(document.RootElement), null);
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

    private static StorageBinding Binding() => new(
        Vectors.GetProperty("binding").GetProperty("entities").EnumerateArray().Select(e => new StorageEntity(
            new EntityId(e.GetProperty("entity").GetUInt64()), Text(e, "object")!,
            e.GetProperty("columns").EnumerateArray().Select(c =>
                new StorageColumn(new FieldId(c[0].GetUInt64()), c[1].GetString()!, c[2].GetString()!)).ToArray()))
            .ToArray(), []);

    // Field ids match the binding; the planner's own column ids are the field id plus 100.
    private static MutationEntitySchema Entity(ulong id, string name, params ulong[] fields) => new(
        new EntityId(id), name,
        fields.Select(x => new ColumnId(x + 100)).ToHashSet(),
        fields.ToDictionary(x => new FieldId(x), x => (ColumnId?)new ColumnId(x + 100)),
        new ColumnId(fields[0] + 100));

    private static MutationFieldValue Set(ulong field, object? value) => new(new ColumnId(field + 100), value);

    private static ExecutionMutationIR Ir(string? batch)
    {
        var customer = Entity(1, "Customer", 11, 12, 13, 14);
        var order = Entity(2, "Order", 21, 22, 23);
        var tenant = AuthorizationPredicate.Equal(
            AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
            AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));
        var open = new SemanticFieldFilter(new FieldId(13), SemanticFilterOperator.Eq, "open");
        var five = new SemanticFieldFilter(new FieldId(21), SemanticFilterOperator.Eq, 5);

        MutationOperation[] operations =
        [
            new(customer, MutationKind.Create, [Set(12, 7), Set(13, "open")], null, null, [new FieldId(11)])
                { RowRules = new MutationRowRules(null, [], tenant) },
            new(order, MutationKind.Create,
                    [MutationFieldValue.FromPrevious(new ColumnId(123), 0, new FieldId(11)), Set(22, 7)], null)
                { RowRules = new MutationRowRules(null, [], tenant) },
            new(customer, MutationKind.Update, [Set(14, 10)], batch == "unfiltered update" ? null : open)
                { RowRules = new MutationRowRules(tenant, [], tenant) },
            new(order, MutationKind.Delete, [], five)
            {
                RowRules = new MutationRowRules(tenant,
                    batch == "related rule" ? [new RelatedRowAuthorization(new RelationshipId(7), tenant)] : [])
            },
            new(customer, MutationKind.Upsert, [Set(11, 1), Set(13, "open")], null,
                    batch == "upsert without conflict" ? null : [new ColumnId(111)])
                { RowRules = new MutationRowRules(tenant, [], tenant) }
        ];
        return new ExecutionMutationIR(operations,
            [new MutationDependency(0, 1, new FieldId(11), new ColumnId(123))]);
    }

    private static MutationManifest Manifest(string? batch = null, string authorization = "test-authorization") =>
        MutationManifest.From(Ir(batch), new SemanticPlanAuthorizationBinding("test-contract", authorization));

    private static WriteDescription Description(JsonElement d) => new(
        d.GetProperty("atomic").GetBoolean(),
        Strings(d, "objects"),
        Strings(d, "functions"),
        d.GetProperty("steps").EnumerateArray().Select(s => new WriteStep(
            Text(s, "kind")!,
            Text(s, "object")!,
            Assignments(s, "assignments"),
            Assignments(s, "onConflict"),
            Predicate(s.GetProperty("condition")),
            Predicate(s.GetProperty("newValueRule")),
            Strings(s, "conflictColumns"),
            Strings(s, "returning"))).ToArray());

    private static WriteAssignment[] Assignments(JsonElement step, string name) =>
        step.GetProperty(name).EnumerateArray()
            .Select(a => new WriteAssignment(a[0].GetString()!, Operand(a[1]))).ToArray();

    private static AccessPredicate? Predicate(JsonElement p) => p.ValueKind == JsonValueKind.Null
        ? null
        : new AccessPredicate(Text(p, "kind")!,
            p.TryGetProperty("children", out var children)
                ? children.EnumerateArray().Select(x => Predicate(x)!).ToArray()
                : [],
            p.TryGetProperty("left", out var left) ? Operand(left) : null,
            p.TryGetProperty("right", out var right) ? Operand(right) : null);

    private static AccessOperand Operand(JsonElement o) =>
        new(Text(o, "kind")!, o.GetProperty("node").GetInt32(), Text(o, "text")!);

    private static string? Text(JsonElement e, string name) =>
        e.TryGetProperty(name, out var v) ? v.GetString() : null;

    private static string[] Strings(JsonElement e, string name) =>
        e.GetProperty(name).EnumerateArray().Select(x => x.GetString()!).ToArray();

    private static JsonElement Case(string name) =>
        Vectors.GetProperty("cases").EnumerateArray().First(x => Text(x, "name") == name);

    private static JsonElement Load()
    {
        using var stream = typeof(AccessWriteConformanceTests).Assembly.GetManifestResourceStream(
            "Foundgine.Security.Tests.access-write-vectors.json")!;
        using var document = JsonDocument.Parse(stream);
        return document.RootElement.Clone();
    }
}
