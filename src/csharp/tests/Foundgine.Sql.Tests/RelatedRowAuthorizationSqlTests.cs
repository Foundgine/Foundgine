using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.IR;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Providers.Storage.Sql.Tests;

/// <summary>Rows read only to filter or order must obey the related entity's row rule.</summary>
public sealed class RelatedRowAuthorizationSqlTests
{
    private static readonly EntityId Customer = new(1);
    private static readonly EntityId Account = new(2);
    private static readonly FieldId Id = new(1);
    private static readonly FieldId Tenant = new(2);
    private static readonly FieldId Balance = new(3);
    private static readonly FieldId CustomerId = new(4);
    private static readonly RelationshipId Accounts = new(1);

    [Fact]
    public void Relationship_filters_carry_the_related_row_rule()
    {
        foreach (var quantifier in Enum.GetValues<SemanticRelationshipQuantifier>())
            AssertSubquerySecured(Compile(new SemanticQueryOptions(
                Filter: new SemanticRelationshipFilter(Accounts, quantifier,
                    new SemanticFieldFilter(Balance, SemanticFilterOperator.Eq, 1000)))));
    }

    [Fact]
    public void Aggregate_filter_carries_the_related_row_rule() =>
        AssertSubquerySecured(Compile(new SemanticQueryOptions(
            Filter: new SemanticAggregateFilter(
                Accounts, SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Gt, 1))));

    [Fact]
    public void Aggregate_ordering_carries_the_related_row_rule() =>
        AssertSubquerySecured(Compile(new SemanticQueryOptions(
            Order: [new SemanticOrderTerm(Balance, SemanticSortDirection.Desc, [Accounts], SemanticOrderAggregate.Max)],
            Limit: 10)));

    private static void AssertSubquerySecured(SqlPlan plan)
    {
        var sql = plan.CommandText;
        var subquery = sql.IndexOf("(SELECT ", StringComparison.Ordinal);
        Assert.True(subquery >= 0);
        Assert.True(sql[subquery..].Contains("\"TenantId\" = @auth", StringComparison.Ordinal));
        // Every rule needs its own placeholder.
        Assert.True(plan.EffectiveParameters.Select(p => p.Name).Distinct().Count() == plan.EffectiveParameters.Count);
    }

    private static SqlPlan Compile(SemanticQueryOptions options)
    {
        var contract = new SemanticModelBuilder()
            .Entity(Customer, "Customer", e => e
                .Identity(Id, "Id")
                .Field(Tenant, "TenantId", typeof(int))
                .Relationship(Accounts, "Accounts", Account, RelationshipCardinality.Many))
            .Entity(Account, "Account", e => e
                .Identity(Id, "Id")
                .Field(Tenant, "TenantId", typeof(int))
                .Field(Balance, "Balance", typeof(int)))
            .Build()
            .Freeze()
            .CreateSnapshot();

        var root = new SemanticReadNode(1, Customer, [Id], null, null, [], options);
        var authorization = new SemanticAuthorizer(new TenantPolicy())
            .AuthorizeWithEvidence(contract, new SemanticOperation(root));
        var plan = new Planner().Plan(contract, authorization);

        return new SqlCompiler(Metadata()).Compile(plan);
    }

    private static MetadataRegistry Metadata()
    {
        var registry = new MetadataRegistry();
        registry.Register(Entity(Customer, "Customer", (Id, "Id"), (Tenant, "TenantId")));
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
        public AuthorizationPredicate? GetPredicate(EntityId entityId, AuthorizationOperation operation) => Rule;
    }
}
