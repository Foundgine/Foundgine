using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Mutation;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Providers.Storage.Sql.Tests;

/// <summary>Writes must obey the row rules of the rows they change and of the related rows their filter reads.</summary>
public sealed class MutationRowAuthorizationSqlTests
{
    private static readonly EntityId Customer = new(1);
    private static readonly EntityId Account = new(2);
    private static readonly FieldId Id = new(1);
    private static readonly FieldId Tenant = new(2);
    private static readonly FieldId Name = new(3);
    private static readonly FieldId Balance = new(3);
    private static readonly FieldId CustomerId = new(4);
    private static readonly RelationshipId Accounts = new(1);

    private static readonly SemanticFilterExpression RichCustomers = new SemanticRelationshipFilter(
        Accounts, SemanticRelationshipQuantifier.Some,
        new SemanticFieldFilter(Balance, SemanticFilterOperator.Eq, 1000));

    [Fact]
    public void Update_restricts_target_and_related_rows() =>
        AssertRuled(Compile(SemanticMutationKind.Update, RichCustomers), expectedRules: 2);

    [Fact]
    public void Delete_restricts_target_and_related_rows() =>
        AssertRuled(Compile(SemanticMutationKind.Delete, RichCustomers), expectedRules: 2);

    [Fact]
    public void Aggregate_filtered_delete_restricts_counted_rows() =>
        AssertRuled(Compile(SemanticMutationKind.Delete, new SemanticAggregateFilter(
            Accounts, SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Gt, 1)), expectedRules: 2);

    [Fact]
    public void Upsert_does_not_overwrite_rows_outside_the_rule() =>
        AssertRuled(Compile(SemanticMutationKind.Upsert, null), expectedRules: 1);

    [Fact]
    public void Create_must_name_the_callers_tenant()
    {
        NewValueCheck.RequireAll(Write(SemanticMutationKind.Create, Tenant, 7), Caller);
        AssertDenied(Write(SemanticMutationKind.Create, Tenant, 8));
        AssertDenied(Write(SemanticMutationKind.Create, Name, 1));
        AssertDenied(Write(SemanticMutationKind.Create, Tenant, null));
        AssertDenied(Write(SemanticMutationKind.Upsert, Tenant, 8));
    }

    [Fact]
    public void Update_cannot_move_a_row_to_another_tenant()
    {
        NewValueCheck.RequireAll(Write(SemanticMutationKind.Update, Name, 1), Caller);
        NewValueCheck.RequireAll(Write(SemanticMutationKind.Update, Tenant, 7), Caller);
        AssertDenied(Write(SemanticMutationKind.Update, Tenant, 8));
    }

    [Fact]
    public void Plan_changed_after_compilation_is_refused()
    {
        var plan = Compile(SemanticMutationKind.Update, RichCustomers);
        plan.EnsureIntegrity();
        Assert.Throws<MutationNotAppliedException>(() =>
            (plan with { CommandText = "DELETE FROM \"Customer\"" }).EnsureIntegrity());
        Assert.Throws<MutationNotAppliedException>(() => (plan with { Parameters = [] }).EnsureIntegrity());
        Assert.Throws<MutationNotAppliedException>(() =>
            new SqlMutationPlan(plan.CommandText, plan.Parameters, plan.ReturnedFields).EnsureIntegrity());
    }

    [Fact]
    public void Batched_plan_seal_covers_array_contents()
    {
        var ir = Lower(SemanticMutationKind.Create, Tenant, 7);
        var plan = new PostgresBatchedMutationCompiler(Metadata()).Compile(ir);
        plan.EnsureIntegrity();
        var array = (Array)plan.Parameters[0].Value!;
        array.SetValue(8, 0);
        Assert.Throws<MutationNotAppliedException>(() => plan.EnsureIntegrity());
    }

    [Fact]
    public void Compiled_rules_must_match_the_operation()
    {
        var operation = Lower(SemanticMutationKind.Update, Name, 1).Operations[0];
        var enforced = new SqlMutationCompiler(Metadata())
            .Compile(new MutationPlan([operation])).Enforced!;
        MutationAuthority.Require(operation, enforced);
        Assert.Throws<MutationNotAppliedException>(() =>
            MutationAuthority.Require(operation, enforced with { Target = null }));
        Assert.Throws<MutationNotAppliedException>(() =>
            MutationAuthority.Require(operation, enforced with { Values = null }));
        Assert.Throws<MutationNotAppliedException>(() => MutationAuthority.Require(operation, null));
    }

    private static readonly Foundgine.Core.Execution.ExecutionContext Caller =
        new(new Dictionary<string, object?> { ["context.TenantId"] = 7 });

    private static void AssertDenied(IReadOnlyList<NewValueCheck> checks) =>
        Assert.Throws<MutationNotAppliedException>(() => NewValueCheck.RequireAll(checks, Caller));

    private static IReadOnlyList<NewValueCheck> Write(SemanticMutationKind kind, FieldId field, object? value) =>
        new SqlMutationCompiler(Metadata()).Compile(Lower(kind, field, value)).Operations[0].NewValueChecks;

    private static ExecutionMutationIR Lower(SemanticMutationKind kind, FieldId field, object? value)
    {
        var upsert = kind == SemanticMutationKind.Upsert;
        SemanticMutationField[] fields = upsert ? [new(Id, 1), new(field, value)] : [new(field, value)];
        var plan = new SemanticMutationPlan(
            [new SemanticMutationOperationPlan("0", Customer, kind, fields,
                kind == SemanticMutationKind.Update ? RichCustomers : null, upsert ? [Id] : [], [Id], [])],
            []);

        var schema = new Schema();
        var authorized = new MutationAuthorizer(schema, new TenantPolicy()).Authorize(plan);
        return new SemanticMutationExecutionLowerer(schema).Lower(authorized);
    }

    private static void AssertRuled(SqlMutationPlan plan, int expectedRules)
    {
        var claims = plan.Parameters.Where(p => p.ContextPath == "context.TenantId").ToArray();
        Assert.True(claims.Length == expectedRules);
        Assert.True(claims.All(p => plan.CommandText.Contains("\"TenantId\" = @" + p.Name)));
        Assert.True(plan.Parameters.Select(p => p.Name).Distinct().Count() == plan.Parameters.Count);
    }

    private static SqlMutationPlan Compile(SemanticMutationKind kind, SemanticFilterExpression? filter)
    {
        var upsert = kind == SemanticMutationKind.Upsert;
        SemanticMutationField[] fields = kind == SemanticMutationKind.Delete ? []
            : upsert ? [new(Id, 1), new(Name, "new")]
            : [new(Name, "new")];
        var plan = new SemanticMutationPlan(
            [new SemanticMutationOperationPlan("0", Customer, kind, fields, filter,
                upsert ? [Id] : [], kind == SemanticMutationKind.Delete ? [] : [Id], [])],
            []);

        var schema = new Schema();
        var authorized = new MutationAuthorizer(schema, new TenantPolicy()).Authorize(plan);
        var ir = new SemanticMutationExecutionLowerer(schema).Lower(authorized);
        return new SqlMutationCompiler(Metadata()).Compile(ir).Operations[0];
    }

    private static MetadataRegistry Metadata()
    {
        var registry = new MetadataRegistry();
        registry.Register(Entity(Customer, "Customer", (Id, "Id"), (Tenant, "TenantId"), (Name, "Name")));
        registry.Register(Entity(Account, "Account",
            (Id, "Id"), (Tenant, "TenantId"), (Balance, "Balance"), (CustomerId, "CustomerId")));
        registry.Register(new RelationshipMetadata(Accounts, Customer, Account, "Accounts",
            new ColumnReference(Customer, new ColumnId(101)), new ColumnReference(Account, new ColumnId(204))));
        return registry;
    }

    private static EntityMetadata Entity(EntityId id, string name, params (FieldId Id, string Name)[] fields)
    {
        var columns = fields
            .Select((f, i) => new ColumnMetadata(new ColumnId(id.Value * 100 + (ulong)i + 1), f.Name))
            .ToArray();
        var mapped = fields
            .Select((f, i) => new FieldMetadata(f.Id, f.Name, typeof(int), new ColumnReference(id, columns[i].Id)))
            .ToArray();
        return new EntityMetadata(id, name, columns, name, mapped, new ColumnReference(id, columns[0].Id));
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
            new(Accounts, Customer, Account, "Accounts", new ColumnId(101), new ColumnId(204));
    }

    private sealed class TenantPolicy : ISemanticAuthorizationPolicy
    {
        private static readonly AuthorizationPredicate Rule = new(
            AuthorizationPredicateKind.Equal,
            Left: new AuthorizationPredicate(AuthorizationPredicateKind.MemberAccess, "TenantId",
                Left: new AuthorizationPredicate(AuthorizationPredicateKind.ResourceParameter, "row")),
            Right: new AuthorizationPredicate(AuthorizationPredicateKind.MemberAccess, "TenantId",
                Left: new AuthorizationPredicate(AuthorizationPredicateKind.ContextParameter, "context")));

        public bool CanAccessEntity(EntityId entityId) => true;
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => true;
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => true;
        public bool CanWriteEntity(EntityId entityId) => true;
        public bool CanWriteField(EntityId entityId, FieldId fieldId) => true;
        public AuthorizationPredicate? GetPredicate(EntityId entityId, AuthorizationOperation operation) => Rule;
    }
}
