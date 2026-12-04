using Foundgine.CoffeeBeanery.BenchmarkApi;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization;
using Xunit;

namespace Foundgine.CoffeeBeanery.BenchmarkApi.Tests;

public sealed class CoffeeBeaneryFluentAuthorizationTests
{
    [Fact]
    public void Benchmark_role_preserves_unrestricted_semantic_reads_and_writes()
    {
        var model = new CoffeeBeaneryModel().BuildAuthorization();
        var policy = model.CreatePolicy(CoffeeBeaneryBenchmarkAuthorization.CreatePrincipal);

        foreach (var entity in new[] { "Customer", "CustomerBankingRelationship", "Contract", "Transaction" })
        {
            var id = EntityId.Create(entity);
            Assert.True(policy.GetEntityAccess(id, AuthorizationOperation.Read).IsAllowed, $"{entity} read should be allowed");
            Assert.True(policy.GetEntityAccess(id, AuthorizationOperation.Write).IsAllowed, $"{entity} write should be allowed");
        }
    }

    [Fact]
    public void Benchmark_role_preserves_the_three_declared_graph_relationships()
    {
        var model = new CoffeeBeaneryModel().BuildAuthorization();
        var policy = model.CreatePolicy(CoffeeBeaneryBenchmarkAuthorization.CreatePrincipal);

        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("Customer"), RelationshipId.Create("Customer", "CustomerBankingRelationship"),
            AuthorizationOperation.Read).IsAllowed);
        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("CustomerBankingRelationship"), RelationshipId.Create("CustomerBankingRelationship", "Contract"),
            AuthorizationOperation.Read).IsAllowed);
        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("Contract"), RelationshipId.Create("Contract", "Transaction"),
            AuthorizationOperation.Read).IsAllowed);
        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("Customer"), RelationshipId.Create("Customer", "CustomerBankingRelationship"),
            AuthorizationOperation.Write).IsAllowed);
        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("CustomerBankingRelationship"), RelationshipId.Create("CustomerBankingRelationship", "Contract"),
            AuthorizationOperation.Write).IsAllowed);
        Assert.True(policy.GetRelationshipAccess(
            EntityId.Create("Contract"), RelationshipId.Create("Contract", "Transaction"),
            AuthorizationOperation.Write).IsAllowed);
    }

    [Fact]
    public void Benchmark_role_preserves_read_and_write_access_to_fields()
    {
        var model = new CoffeeBeaneryModel().BuildAuthorization();
        var policy = model.CreatePolicy(CoffeeBeaneryBenchmarkAuthorization.CreatePrincipal);
        var entity = EntityId.Create("Customer");
        var field = FieldId.Create("Customer", "FirstName");

        Assert.True(policy.GetFieldAccess(entity, field, AuthorizationOperation.Read).IsAllowed);
        Assert.True(policy.GetFieldAccess(entity, field, AuthorizationOperation.Write).IsAllowed);
    }

    [Fact]
    public void Unknown_role_does_not_inherit_the_benchmark_grants()
    {
        var model = new CoffeeBeaneryModel().BuildAuthorization();
        var principal = new System.Security.Claims.ClaimsPrincipal(
            new System.Security.Claims.ClaimsIdentity(
                [new System.Security.Claims.Claim(System.Security.Claims.ClaimTypes.Role, "mallory")],
                authenticationType: "test"));
        var policy = model.CreatePolicy(() => principal);

        Assert.False(policy.GetEntityAccess(EntityId.Create("Customer"), AuthorizationOperation.Read).IsAllowed);
        Assert.False(policy.GetEntityAccess(EntityId.Create("Customer"), AuthorizationOperation.Write).IsAllowed);
    }
}
