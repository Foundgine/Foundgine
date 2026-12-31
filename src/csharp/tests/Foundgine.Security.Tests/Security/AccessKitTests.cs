using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.InMemory;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Security.Tests.Security;

/// <summary>
/// Runs src/conformance/access-kit-scenarios.json against the in-memory inspector and a test-only document
/// adapter. Both are checked against the same authority.
/// </summary>
public sealed class AccessKitTests
{
    private static readonly JsonElement Kit = Load();
    private static readonly Metadata Model = new();

    public static TheoryData<string, string> DocumentCases()
    {
        var data = new TheoryData<string, string>();
        foreach (var (section, operation) in new[] { ("documentRead", "read"), ("documentWrite", "write") })
        foreach (var item in Kit.GetProperty(section).EnumerateArray())
            data.Add(operation, item.GetProperty("name").GetString()!);
        return data;
    }

    public static TheoryData<string, string> MemoryCases()
    {
        var data = new TheoryData<string, string>();
        foreach (var item in Kit.GetProperty("memory").EnumerateArray())
            data.Add(item.GetProperty("operation").GetString()!, item.GetProperty("name").GetString()!);
        return data;
    }

    [Theory]
    [MemberData(nameof(DocumentCases))]
    public void A_document_artifact_gets_the_shared_verdict(string operation, string name)
    {
        var item = Kit.GetProperty(operation == "read" ? "documentRead" : "documentWrite").EnumerateArray()
            .First(x => x.GetProperty("name").GetString() == name);
        var gate = Gate(new DocumentAccessInspector(), DocumentBinding());
        var artifact = new DocumentArtifact(item.GetProperty("artifact").GetRawText());

        Verdict(item.GetProperty("expected").GetString()!, () =>
        {
            if (operation == "read") gate.Approve("test", ExecutionManifest.From(Read(null)), artifact, Context);
            else gate.ApproveWrite("test", Manifest(Write(null)), artifact, Context);
        });
    }

    [Theory]
    [MemberData(nameof(MemoryCases))]
    public void An_in_memory_artifact_gets_the_shared_verdict(string operation, string name)
    {
        var expected = Kit.GetProperty("memory").EnumerateArray().First(x =>
                x.GetProperty("operation").GetString() == operation && x.GetProperty("name").GetString() == name)
            .GetProperty("expected").GetString()!;
        var gate = Gate(new InMemoryAccessInspector(Model), MemoryBinding(name == "optional relationship"));

        // These are part of the authority itself: the engine cannot carry it out, so nothing may be approved.
        var authority = name is "filter on a child" or "relationship filter" or "upsert with a filter"
            or "new-value rule the engine would skip"
            ? name
            : null;
        var artifact = authority ?? (name is "faithful" or "optional relationship" ? null : name);

        Verdict(expected, () =>
        {
            if (operation == "read")
                gate.Approve("test", ExecutionManifest.From(Read(authority)), new InMemoryPlan(Read(artifact)),
                    Context);
            else gate.ApproveWrite("test", Manifest(Write(authority)), Write(artifact), Context);
        });
    }

    [Fact]
    public async Task An_approved_read_returns_only_authorized_rows()
    {
        var gate = Gate(new InMemoryAccessInspector(Model), MemoryBinding(false));
        var ir = Read(null);
        var compiler = new InMemoryCompiler(Model, Data());
        var plan = compiler.Compile(ir);
        var approval = gate.Approve("test", ExecutionManifest.From(ir), plan, Context);

        var checkedContext = gate.EnsureApproved(approval, ExecutionManifest.From(ir), plan, Context);
        var result = await compiler.ExecuteAsync(plan, checkedContext);

        var row = Assert.Single(result.Rows);
        Assert.Equal(1, row.EffectiveCells[new ExecutionCellKey(1, new EntityId(1), new FieldId(11))]);
        Assert.Equal(5, row.EffectiveCells[new ExecutionCellKey(2, new EntityId(2), new FieldId(21))]);
    }

    [Fact]
    public void An_approved_write_leaves_other_tenants_alone()
    {
        var gate = Gate(new InMemoryAccessInspector(Model), MemoryBinding(false));
        var ir = Write(null);
        var approval = gate.ApproveWrite("test", Manifest(ir), ir, Context);
        var data = Data();

        var checkedContext = gate.EnsureApproved(approval, Manifest(ir), ir, Context);
        new InMemoryMutationExecutionProvider(Model, data).ExecuteBatch(ir, checkedContext);

        Assert.Equal(new[] { 10, 0 }, data.Rows(new EntityId(1)).Select(x => (int)x.Values[new FieldId(14)]!).ToArray());
    }

    [Fact]
    public void A_changed_artifact_loses_its_approval()
    {
        var gate = Gate(new InMemoryAccessInspector(Model), MemoryBinding(false));
        var ir = Write(null);
        var approval = gate.ApproveWrite("test", Manifest(ir), ir, Context);

        Verdict("access.approval.mismatch",
            () => gate.EnsureApproved(approval, Manifest(ir), Write("value changed")));
    }

    private static readonly ExecutionContext Context =
        new(new Dictionary<string, object?> { ["context.TenantId"] = 7 });

    private static void Verdict(string expected, Action action)
    {
        if (expected == "approved") action();
        else Assert.Equal(expected, Assert.Throws<AccessRejectedException>(action).Code);
    }

    private static AccessGate Gate(IArtifactInspector inspector, StorageBinding binding) => new(
    [
        new ProviderRegistration("test", inspector,
            Enum.GetValues<AccessGuarantee>().ToDictionary(x => x, _ => CapabilityLevel.Verified), binding)
    ]);

    private static StorageBinding DocumentBinding() => new(
    [
        new StorageEntity(new EntityId(1), "customer",
        [
            new(new FieldId(11), "Id", "_id"), new(new FieldId(12), "TenantId", "tenantId"),
            new(new FieldId(13), "Status", "status"), new(new FieldId(14), "Amount", "amount")
        ]),
        new StorageEntity(new EntityId(2), "order",
        [
            new(new FieldId(21), "Id", "_id"), new(new FieldId(22), "TenantId", "tenantId"),
            new(new FieldId(23), "CustomerId", "customerId")
        ])
    ], [new StorageRelationship(new RelationshipId(7), "_id", "customerId", true)]);

    private static StorageBinding MemoryBinding(bool optional) => new(
        new ulong[] { 1, 2 }.Select(id => Model.GetEntity(new EntityId(id))).Select(e => new StorageEntity(
            e.EntityId, InMemoryAccessInspector.ObjectName(e.EntityId),
            e.EffectiveFields.Select(f =>
                new StorageColumn(f.Id, f.Name, InMemoryAccessInspector.ColumnName(f.Id))).ToArray())).ToArray(),
        [
            new StorageRelationship(new RelationshipId(7), InMemoryAccessInspector.ColumnName(new FieldId(11)),
                InMemoryAccessInspector.ColumnName(new FieldId(23)), optional)
        ]);

    private static AuthorizationPredicate Same(string member, string context) => AuthorizationPredicate.Equal(
        AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), member),
        AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), context));

    private static readonly AuthorizationPredicate Tenant = Same("TenantId", "TenantId");

    private static SemanticFieldFilter Eq(ulong field, object value) =>
        new(new FieldId(field), SemanticFilterOperator.Eq, value);

    private static readonly SemanticPlanAuthorizationBinding Authority = new("test-contract", "test-authorization");

    private static ExecutionIR Read(string? variant)
    {
        SemanticFilterExpression filter = Eq(13, "open");
        if (variant == "relationship filter")
            filter = new SemanticRelationshipFilter(new RelationshipId(7), SemanticRelationshipQuantifier.Some,
                Eq(21, 5));
        var child = new ExecutionIRNode(2, ExecutionOperation.Traverse, new EntityId(2), [new FieldId(21)],
            new RelationshipId(7), null, [],
            variant == "filter on a child" ? new SemanticQueryOptions(Eq(21, 5)) : null,
            variant == "child row rule removed" ? null : Tenant);
        var options = variant == "filter removed" ? null : new SemanticQueryOptions(filter);
        if (variant == "relationship filter")
            options = options! with
            {
                RelatedAuthorization = [new RelatedRowAuthorization(new RelationshipId(7), Tenant)]
            };
        FieldId[] fields = variant == "extra field returned" ? [new(11), new(12)] : [new(11)];
        var root = new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(1), fields, null, null, [child],
            options, variant == "row rule removed" ? null : Tenant);
        return new ExecutionIR(root, [], Authority);
    }

    private static MutationEntitySchema Schema(ulong id, string name, params ulong[] fields) => new(
        new EntityId(id), name, fields.Select(x => new ColumnId(x + 100)).ToHashSet(),
        fields.ToDictionary(x => new FieldId(x), x => (ColumnId?)new ColumnId(x + 100)),
        new ColumnId(fields[0] + 100));

    private static MutationFieldValue Set(ulong field, object value) => new(new ColumnId(field + 100), value);

    private static ExecutionMutationIR Write(string? variant)
    {
        var customer = Schema(1, "Customer", 11, 12, 13, 14);
        var order = Schema(2, "Order", 21, 22, 23);
        SemanticFilterExpression open = variant == "relationship filter"
            ? new SemanticRelationshipFilter(new RelationshipId(7), SemanticRelationshipQuantifier.Some, Eq(21, 5))
            : Eq(13, "open");
        var newValues = variant == "new-value rule the engine would skip" ? Same("Status", "Status") : Tenant;
        List<MutationOperation> operations =
        [
            new(customer, MutationKind.Update, [Set(14, variant == "value changed" ? 11 : 10)], open, null,
                    [new FieldId(11)])
                { RowRules = new MutationRowRules(variant == "update row rule removed" ? null : Tenant, [], newValues) },
            new(order, MutationKind.Create,
                    [MutationFieldValue.FromPrevious(new ColumnId(123), 0, new FieldId(11)), Set(22, 7)], null)
                { RowRules = new MutationRowRules(null, [], Tenant) },
            new(order, MutationKind.Delete, [], Eq(21, 5))
                { RowRules = new MutationRowRules(variant == "delete row rule removed" ? null : Tenant, []) },
            new(customer, MutationKind.Upsert, [Set(11, 1), Set(12, 7), Set(13, "open")],
                    variant == "upsert with a filter" ? Eq(13, "open") : null, [new ColumnId(111)])
                { RowRules = new MutationRowRules(Tenant, [], Tenant) }
        ];
        if (variant == "extra operation") operations.Add(operations[2]);
        return new ExecutionMutationIR(operations,
            [new MutationDependency(0, 1, new FieldId(11), new ColumnId(123))]);
    }

    private static MutationManifest Manifest(ExecutionMutationIR ir) => MutationManifest.From(ir, Authority);

    private static InMemoryDataSet Data()
    {
        static InMemoryRow Row(ulong entity, params (ulong Field, object Value)[] values) =>
            new(new EntityId(entity), values.ToDictionary(x => new FieldId(x.Field), x => (object?)x.Value));

        return new InMemoryDataSet()
            .Add(Row(1, (11, 1), (12, 7), (13, "open"), (14, 0)))
            .Add(Row(1, (11, 2), (12, 8), (13, "open"), (14, 0)))
            .Add(Row(2, (21, 5), (22, 7), (23, 1)))
            .Add(Row(2, (21, 6), (22, 8), (23, 1)));
    }

    private sealed class Metadata : IMetadataProvider
    {
        private static EntityMetadata Entity(ulong id, string name, params (ulong Id, string Name, Type Type)[] fields)
        {
            var entity = new EntityId(id);
            ColumnReference Column(ulong field) => new(entity, new ColumnId(field + 100));
            return new EntityMetadata(entity, name, [], null,
                fields.Select(f => new FieldMetadata(new FieldId(f.Id), f.Name, f.Type, Column(f.Id))).ToArray(),
                Column(fields[0].Id));
        }

        private readonly EntityMetadata _customer = Entity(1, "Customer", (11, "Id", typeof(int)),
            (12, "TenantId", typeof(int)), (13, "Status", typeof(string)), (14, "Amount", typeof(int)));

        private readonly EntityMetadata _order = Entity(2, "Order", (21, "Id", typeof(int)),
            (22, "TenantId", typeof(int)), (23, "CustomerId", typeof(int)));

        public EntityMetadata GetEntity(EntityId id) => id.Value == 1 ? _customer : _order;

        public RelationshipMetadata GetRelationship(RelationshipId id) => new(id, new EntityId(1), new EntityId(2),
            "Orders", new ColumnReference(new EntityId(1), new ColumnId(111)),
            new ColumnReference(new EntityId(2), new ColumnId(123)));

        public ModelMetadata GetModel(ModelId id) => throw new NotSupportedException();
        public ConnectionMetadata GetConnection(ConnectionId id) => throw new NotSupportedException();
        public ConversionMetadata? FindConversion(Type source, Type target) => null;
        public AuthorizationMetadata GetAuthorization(AuthorizationId id) => throw new NotSupportedException();
    }

    private static JsonElement Load()
    {
        using var stream = typeof(AccessKitTests).Assembly.GetManifestResourceStream(
            "Foundgine.Security.Tests.access-kit-scenarios.json")!;
        using var document = JsonDocument.Parse(stream);
        return document.RootElement.Clone();
    }
}
