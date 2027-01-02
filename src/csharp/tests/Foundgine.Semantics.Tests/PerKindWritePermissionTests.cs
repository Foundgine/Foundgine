using System.Security.Claims;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>Granting one kind of change must not grant the others.</summary>
public sealed class PerKindWritePermissionTests
{
    private sealed class Customer { public int Id { get; set; } public string Name { get; set; } = ""; }
    private sealed record Actor(int CustomerId);

    private sealed class Model(Action<FoundgineAuthorizationBuilder<Actor>> declare) : FoundgineModel
    {
        public override void Configure(FoundgineModelBuilder model)
        {
            model.Semantic<Customer>(entity => entity.ToEntity("Customer"));
            model.Authorization<Actor>(declare);
        }
    }

    private static readonly EntityId Entity = EntityId.Create("Customer");

    private static ISemanticAuthorizationPolicy Policy(Action<FoundgineAuthorizationBuilder<Actor>> declare)
    {
        var principal = new ClaimsPrincipal(new ClaimsIdentity([new Claim("role", "r")], "test", "sub", "role"));
        return new Model(declare).BuildAuthorization().CreatePolicy(() => principal);
    }

    private static MutationKind[] Allowed(Action<FoundgineAuthorizationBuilder<Actor>> declare)
    {
        var policy = Policy(declare);
        return Enum.GetValues<MutationKind>().Where(kind => policy.CanMutateEntity(Entity, kind)).ToArray();
    }

    [Fact]
    public void Each_grant_allows_only_its_own_kind()
    {
        Assert.Equal(new[] { MutationKind.Create }, Allowed(a => a.Role("r").Create<Customer>()));
        Assert.Equal(new[] { MutationKind.Update }, Allowed(a => a.Role("r").Update<Customer>()));
        Assert.Equal(new[] { MutationKind.Delete }, Allowed(a => a.Role("r").Delete<Customer>()));
    }

    [Fact]
    public void Upsert_needs_both_create_and_update() =>
        Assert.Equal(new[] { MutationKind.Create, MutationKind.Update, MutationKind.Upsert },
            Allowed(a => a.Role("r").Create<Customer>().Update<Customer>()));

    [Fact]
    public void The_mutation_authorizer_refuses_a_kind_that_was_not_granted()
    {
        var id = new FieldId(1);
        var column = new ColumnId(1);
        var schema = new Schema(new MutationEntitySchema(Entity, "Customer", new HashSet<ColumnId> { column },
            new Dictionary<FieldId, ColumnId?> { [id] = column }, column));
        var authorizer = new MutationAuthorizer(schema, Policy(a => a.Role("r").Create<Customer>()));
        var plan = new SemanticMutationPlanner().Plan(new SemanticMutationOperationGraph(
            [SemanticMutationBuilder.Update(Entity, [new SemanticMutationField(id, 1)])]));

        var refused = Assert.Throws<SemanticAuthorizationException>(() => authorizer.Authorize(plan));

        Assert.Contains("Update", refused.Message);
    }

    private sealed class Schema(MutationEntitySchema entity) : IMutationSchema
    {
        public MutationEntitySchema GetEntity(EntityId entityId) => entity;
        public MutationRelationshipSchema GetRelationship(RelationshipId relationshipId) =>
            throw new KeyNotFoundException();
    }
}
