using Foundgine.Core.Abstractions;
using Foundgine.Providers.Aot;
using Foundgine.SupplyChain.Domain;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.IR;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql;
using Foundgine.SupplyChain.Application;
using Xunit;

namespace Foundgine.SupplyChain.Tests;

public sealed class AotAndPlanningTests
{
    [Fact]
    public void Fluent_metadata_names_entities_after_the_model_and_storage_after_the_erp_row()
    {
        var customer = SupplyChainSemanticConfiguration.Metadata.GetEntity(SupplyChainSemanticConfiguration.Customer);
        var order = SupplyChainSemanticConfiguration.Metadata.GetEntity(SupplyChainSemanticConfiguration.SalesOrder);

        Assert.Equal("Customer", customer.Name);
        Assert.Equal("customers", customer.EffectiveStorageName);
        Assert.Equal("SalesOrder", order.Name);
        Assert.Equal("orders", order.EffectiveStorageName);
    }

    [Fact]
    public void Semantic_handles_expose_named_fields_without_numeric_ids()
    {
        Assert.Equal("QuantityOnHand", SupplyChainSemantics.InventoryPosition.QuantityOnHand.Name);
        Assert.Equal(SupplyChainSemanticConfiguration.InventoryPosition,
            SupplyChainSemantics.InventoryPosition.Entity);
    }

    [Fact]
    public void Semantic_query_compiles_to_provider_sql_without_repository_sql()
    {
        var operation = new SemanticOperation(new SemanticReadNode(
            1,
            SupplyChainSemanticConfiguration.CatalogProduct,
            SupplyChainSemantics.CatalogProduct.All,
            null,
            null,
            [],
            new SemanticQueryOptions(
                SupplyChainSemantics.CatalogProduct.Id.Eq(42))));

        var plan = new Planner().Plan(operation) with
        {
            AuthorizationBinding = new SemanticPlanAuthorizationBinding("test-contract", "test-authorization")
        };
        var sql = new SqlCompiler(SupplyChainSemanticConfiguration.Metadata).Compile(plan);

        Assert.Contains("products", sql.CommandText, StringComparison.OrdinalIgnoreCase);
        Assert.Contains("WHERE", sql.CommandText, StringComparison.OrdinalIgnoreCase);
        Assert.Single(sql.EffectiveParameters);
    }

    [Fact]
    public void Semantic_model_is_discovered_from_generated_metadata_and_enriched_by_application_configuration()
    {
        var model = SupplyChainSemanticConfiguration.Model;

        Assert.Contains(model.Entities, entity => entity.Id == SupplyChainSemanticConfiguration.Customer);
        Assert.Contains(model.Entities, entity => entity.Id == SupplyChainSemanticConfiguration.Shipment);
        Assert.NotNull(model.Get(SupplyChainSemanticConfiguration.Customer).Identity);
    }
}
