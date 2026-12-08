using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Semantics;
using Foundgine.SupplyChain.Advanced.Semantics.Configuration;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Tests;

public sealed class YamlConfigurationTests
{
    [Theory]
    [InlineData(1, false)]
    [InlineData(2, true)]
    public void Yaml_overlay_is_applied_to_the_existing_metadata_pipeline(int productVersion, bool hasGoodsAlias)
    {
        var registry = new SupplyChainModel(productVersion).Build();
        var integration = registry.GetIntegrationMetadata("SupplyChainAdvanced", "3.4.6");
        Assert.Equal(17, integration.DatabaseSources.Count);
        var supplierJoin = integration.Models.Single(model => model.Name == "PurchaseOrder")
            .Relationships.Single(relationship => relationship.Name == "supplier");
        Assert.Equal("SupplierId", supplierJoin.SourceProperty);
        Assert.Equal("Id", supplierJoin.TargetProperty);
        var model = SemanticModelDiscovery.FromMetadata(registry).Build();
        var product = model.Entities.Single(entity => entity.Name == "Product");
        var supplier = model.Entities.Single(entity => entity.Name == "Supplier");
        var purchaseOrder = model.Entities.Single(entity => entity.Name == "PurchaseOrder");
        var category = product.Fields.Single(field => field.Name == "Category");
        Assert.Equal(
            Foundgine.Core.Semantic.SemanticFieldCapabilities.Filterable |
            Foundgine.Core.Semantic.SemanticFieldCapabilities.Sortable |
            Foundgine.Core.Semantic.SemanticFieldCapabilities.Selectable,
            category.Capabilities);

        Assert.Contains(product.EffectiveAliases, alias => alias.Name == "Item");
        Assert.Contains(product.EffectiveAliases, alias => alias.Name == "Item2");
        Assert.Equal(hasGoodsAlias, product.EffectiveAliases.Any(alias => alias.Name == "Goods"));
        Assert.Equal(95, supplier.EffectiveAliases.Single(alias => alias.Name == "Vendor").Weight);
        Assert.Equal(90, supplier.EffectiveAliases.Single(alias => alias.Name == "Seller").Weight);
        Assert.Equal(80, supplier.Fields.Single(field => field.Name == "Name").EffectiveAliases
            .Single(alias => alias.Name == "TradingName").Weight);
        Assert.Equal(100, purchaseOrder.EffectiveAliases.Single(alias => alias.Name == "PO").Weight);
        Assert.Contains(product.Relationships, relationship => relationship.Name == "components");
        Assert.Contains(supplier.Relationships, relationship => relationship.Name == "purchaseOrders");
        Assert.Equal(85, purchaseOrder.Relationships.Single(relationship => relationship.Name == "supplier")
            .EffectiveAliases.Single(alias => alias.Name == "vendor").Weight);

        // YAML contributes the topology; the fluent overlay still contributes rich field semantics.
        Assert.Contains(product.Fields.Single(field => field.Name == "Sku").EffectiveAliases,
            alias => alias.Name == "PartNumber");
        Assert.Contains(product.Fields.Single(field => field.Name == "SafetyStock").EffectiveConstraints,
            constraint => constraint.Kind == Foundgine.Core.Semantic.SemanticConstraintKind.Range);
    }

    [Fact]
    public void Yaml_integration_plan_covers_all_advanced_supply_chain_models()
    {
        var compilation = FoundgineYamlConfigurationCompiler.CompileEmbedded(
            typeof(SupplyChainModel).Assembly, "Foundgine.SupplyChain.Advanced.Configuration.", "supply-chain.yaml");
        var plan = FoundgineYamlIntegrationCompiler.Compile(compilation,
            new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) { ["Product"] = "v1" });

        Assert.Equal(17, plan.DatabaseSources.Count);
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "Product" && source.Table == "products");
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "ProductComponent" && source.Table == "product_components");
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "InventoryLot" && source.Table == "inventory");
    }
}
