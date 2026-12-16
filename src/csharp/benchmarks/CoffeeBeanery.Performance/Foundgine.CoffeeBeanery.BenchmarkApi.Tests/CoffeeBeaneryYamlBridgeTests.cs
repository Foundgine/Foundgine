using Foundgine.Benchmarks.YamlModel;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;
using Xunit;

namespace Foundgine.CoffeeBeanery.BenchmarkApi.Tests;

public sealed class CoffeeBeaneryYamlBridgeTests
{
    private static readonly MetadataRegistry Registry = CoffeeBeaneryYaml.BuildRegistry();

    [Theory]
    [InlineData("Customer", "Banking.Customer")]
    [InlineData("CustomerBankingRelationship", "Banking.CustomerBankingRelationship")]
    [InlineData("Contract", "Lending.Contract")]
    [InlineData("Transaction", "Lending.Transaction")]
    public void Entities_use_the_physical_schemas_of_the_migrations(string entity, string storage)
    {
        var metadata = Registry.Get(EntityId.Create(entity));
        Assert.Equal(storage, metadata.StorageName);
        Assert.NotNull(metadata.PrimaryKey);
    }

    [Fact]
    public void The_benchmark_graph_path_is_declared_by_the_yaml_relationships()
    {
        Assert.Equal(EntityId.Create("CustomerBankingRelationship"), Registry.GetRelationship(
            RelationshipId.Create("Customer", CoffeeBeaneryYaml.CustomerToRelationships)).Target);
        Assert.Equal(EntityId.Create("Contract"), Registry.GetRelationship(
            RelationshipId.Create("CustomerBankingRelationship", CoffeeBeaneryYaml.RelationshipToContracts)).Target);
        Assert.Equal(EntityId.Create("Transaction"), Registry.GetRelationship(
            RelationshipId.Create("Contract", CoffeeBeaneryYaml.ContractToTransactions)).Target);
    }

    [Fact]
    public void Foreign_keys_are_the_yaml_source_and_target_properties()
    {
        var relationship = Registry.GetRelationship(RelationshipId.Create("Customer", CoffeeBeaneryYaml.CustomerToRelationships));
        Assert.Equal(ColumnId.Create("Banking.Customer", "Id"), relationship.SourceKey.ColumnId);
        Assert.Equal(ColumnId.Create("Banking.CustomerBankingRelationship", "CustomerId"), relationship.TargetKey.ColumnId);
        Assert.True(relationship.IsCollection);
    }

    [Fact]
    public void The_registry_carries_the_yaml_integration_contract()
    {
        Assert.Single(Registry.IntegrationMetadatas);
    }
}
