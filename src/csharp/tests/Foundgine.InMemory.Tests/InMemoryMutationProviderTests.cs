using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.InMemory;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.InMemory.Tests;

/// <summary>The caller is tenant 7; row 2 belongs to tenant 8 and row 3 to nobody.</summary>
public sealed class InMemoryMutationProviderTests
{
    private static readonly EntityId Customer = new(1);
    private static readonly FieldId Id = new(1);
    private static readonly FieldId Tenant = new(2);
    private static readonly FieldId Balance = new(3);
    private const string Seed = "1,7,10;2,8,10;3,,10;4,7,99";
    private static readonly SemanticFilterExpression AllTens =
        new SemanticFieldFilter(Balance, SemanticFilterOperator.Eq, 10);

    private readonly InMemoryDataSet _data = new InMemoryDataSet()
        .Add(Row(1, 7, 10)).Add(Row(2, 8, 10)).Add(Row(3, null, 10)).Add(Row(4, 7, 99));

    [Fact]
    public void Update_changes_only_the_callers_rows()
    {
        Run(SemanticMutationKind.Update, AllTens, (Balance, 20));
        Assert.Equal("1,7,20;2,8,10;3,,10;4,7,99", Table());
    }

    [Fact]
    public void Delete_removes_only_the_callers_rows()
    {
        Run(SemanticMutationKind.Delete, AllTens);
        Assert.Equal("2,8,10;3,,10;4,7,99", Table());
    }

    [Fact]
    public void An_or_filter_cannot_widen_the_write()
    {
        Run(SemanticMutationKind.Delete, new SemanticOrFilter([
            new SemanticFieldFilter(Id, SemanticFilterOperator.Eq, 2),
            new SemanticFieldFilter(Id, SemanticFilterOperator.Eq, 3)
        ]));
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public void Create_for_another_tenant_is_refused()
    {
        Assert.Throws<MutationNotAppliedException>(() =>
            Run(SemanticMutationKind.Create, null, (Id, 5), (Tenant, 8), (Balance, 1)));
        Assert.Equal(Seed, Table());
        Run(SemanticMutationKind.Create, null, (Id, 5), (Tenant, 7), (Balance, 1));
        Assert.Equal(Seed + ";5,7,1", Table());
    }

    [Fact]
    public void Update_cannot_move_a_row_to_another_tenant()
    {
        Assert.Throws<MutationNotAppliedException>(() => Run(SemanticMutationKind.Update, AllTens, (Tenant, 8)));
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public void Upsert_cannot_overwrite_another_tenants_row()
    {
        var result = Run(SemanticMutationKind.Upsert, null, (Id, 2), (Tenant, 7), (Balance, 1));
        Assert.Equal(0, result.Results[0].AffectedRows);
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public void Upsert_with_nothing_to_update_affects_no_row()
    {
        _conflicts = [Id, Tenant];
        var result = Run(SemanticMutationKind.Upsert, null, (Id, 1), (Tenant, 7));
        Assert.Equal(0, result.Results[0].AffectedRows);
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public async Task The_provider_runs_through_the_mutation_engine()
    {
        var model = new SemanticModelBuilder()
            .Entity(Customer, "Customer", c => c
                .Identity(Id, "Id")
                .Field(Tenant, "TenantId", typeof(int))
                .Field(Balance, "Balance", typeof(int)))
            .Build();
        var engine = new FoundgineMutationEngine(new Schema(), new TenantPolicy(),
            new InMemoryMutationExecutionProvider(Metadata(), _data), model);
        var request = new SemanticMutationRequest(new SemanticMutationOperationGraph([
            SemanticMutationBuilder.Update(Customer, [new SemanticMutationField(Balance, 20)], AllTens)
        ]));

        await engine.ExecuteAsync(request,
            new ExecutionContext(new Dictionary<string, object?> { ["context.TenantId"] = 7 }));

        Assert.Equal("1,7,20;2,8,10;3,,10;4,7,99", Table());
    }

    [Fact]
    public void A_duplicate_key_is_not_applied()
    {
        Assert.Throws<MutationNotAppliedException>(() =>
            Run(SemanticMutationKind.Create, null, (Id, 2), (Tenant, 7), (Balance, 1)));
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public void A_batch_with_a_failing_second_write_writes_nothing()
    {
        var ir = Lower(
            Operation("0", SemanticMutationKind.Create, null, (Id, 5), (Tenant, 7), (Balance, 1)),
            Operation("1", SemanticMutationKind.Create, null, (Id, 1), (Tenant, 7), (Balance, 1)));

        Assert.Throws<MutationNotAppliedException>(() => new InMemoryMutationExecutionProvider(Metadata(), _data)
            .ExecuteBatch(ir, new ExecutionContext(new Dictionary<string, object?> { ["context.TenantId"] = 7 })));
        Assert.Equal(Seed, Table());
    }

    [Fact]
    public void A_missing_claim_writes_nothing()
    {
        Assert.ThrowsAny<Exception>(() => new InMemoryMutationExecutionProvider(Metadata(), _data)
            .ExecuteBatch(Lower(SemanticMutationKind.Delete, AllTens), new ExecutionContext()));
        Assert.Equal(Seed, Table());
    }

    private FieldId[] _conflicts = [Id];

    private MutationBatchResult Run(SemanticMutationKind kind, SemanticFilterExpression? filter,
        params (FieldId Field, object? Value)[] values) =>
        new InMemoryMutationExecutionProvider(Metadata(), _data).ExecuteBatch(Lower(kind, filter, values),
            new ExecutionContext(new Dictionary<string, object?> { ["context.TenantId"] = 7 }));

    private ExecutionMutationIR Lower(SemanticMutationKind kind, SemanticFilterExpression? filter,
        params (FieldId Field, object? Value)[] values) =>
        Lower(Operation("0", kind, filter, values));

    private SemanticMutationOperationPlan Operation(string id, SemanticMutationKind kind,
        SemanticFilterExpression? filter, params (FieldId Field, object? Value)[] values) =>
        new(id, Customer, kind,
            values.Select(v => new SemanticMutationField(v.Field, v.Value)).ToArray(), filter,
            kind == SemanticMutationKind.Upsert ? _conflicts : [],
            kind == SemanticMutationKind.Delete ? [] : [Id], []);

    private ExecutionMutationIR Lower(params SemanticMutationOperationPlan[] operations)
    {
        var plan = new SemanticMutationPlan(operations, []);
        var schema = new Schema();
        return new SemanticMutationExecutionLowerer(schema)
            .Lower(new MutationAuthorizer(schema, new TenantPolicy()).Authorize(plan));
    }

    private string Table() => string.Join(";", _data.Rows(Customer)
        .Select(r => $"{r.Values[Id]},{r.Values[Tenant]},{r.Values[Balance]}")
        .OrderBy(x => x, StringComparer.Ordinal));

    private static InMemoryRow Row(int id, int? tenant, int balance) => new(Customer,
        new Dictionary<FieldId, object?> { [Id] = id, [Tenant] = tenant, [Balance] = balance });

    private static MetadataRegistry Metadata()
    {
        ColumnMetadata[] columns = [new(new ColumnId(101), "Id"), new(new ColumnId(102), "TenantId"),
            new(new ColumnId(103), "Balance")];
        var registry = new MetadataRegistry();
        registry.Register(new EntityMetadata(Customer, "Customer", columns, "Customer",
            [
                new FieldMetadata(Id, "Id", typeof(int), new ColumnReference(Customer, columns[0].Id)),
                new FieldMetadata(Tenant, "TenantId", typeof(int), new ColumnReference(Customer, columns[1].Id)),
                new FieldMetadata(Balance, "Balance", typeof(int), new ColumnReference(Customer, columns[2].Id))
            ],
            new ColumnReference(Customer, columns[0].Id)));
        return registry;
    }

    private sealed class Schema : IMutationSchema
    {
        public MutationEntitySchema GetEntity(EntityId entityId)
        {
            var entity = Metadata().GetEntity(entityId);
            return new MutationEntitySchema(entity.EntityId, entity.Name,
                entity.Columns.Select(c => c.Id).ToHashSet(),
                entity.EffectiveFields.ToDictionary(f => f.Id, f => (ColumnId?)f.Column!.ColumnId),
                entity.PrimaryKey!.ColumnId);
        }

        public MutationRelationshipSchema GetRelationship(RelationshipId relationshipId) =>
            throw new NotSupportedException();
    }

    private sealed class TenantPolicy : ISemanticAuthorizationPolicy
    {
        private static readonly AuthorizationPredicate Rule = AuthorizationPredicate.Equal(
            AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
            AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));

        public bool CanAccessEntity(EntityId entityId) => true;
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => true;
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => true;
        public bool CanWriteEntity(EntityId entityId) => true;
        public bool CanWriteField(EntityId entityId, FieldId fieldId) => true;
        public AuthorizationPredicate? GetPredicate(EntityId entityId, AuthorizationOperation operation) => Rule;
    }
}
