using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Semantics;
using Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

public sealed class YamlConfigurationTests
{
    [Theory]
    [InlineData(1, false)]
    [InlineData(2, true)]
    public void Yaml_overlay_is_applied_to_the_existing_metadata_pipeline(int productVersion, bool hasGoodsAlias)
    {
        var registry = new SupplyChainModel(productVersion).Build();
        var integration = registry.GetIntegrationMetadata("SupplyChainAdvanced", "3.5.1");
        Assert.Equal(17, integration.DatabaseSources.Count);
        var supplierJoin = integration.Models.Single(model => model.Name == "PurchaseOrder")
            .Relationships.Single(relationship => relationship.Name == "supplier");
        Assert.Equal("SupplierId", supplierJoin.SourceProperty);
        Assert.Equal("Id", supplierJoin.TargetProperty);
        var model = SemanticModelDiscovery.FromMetadata(registry).Build();
        var product = model.Entities.Single(entity => entity.Name == "Product");
        var supplier = model.Entities.Single(entity => entity.Name == "Supplier");
        var purchaseOrder = model.Entities.Single(entity => entity.Name == "PurchaseOrder");
        var productMetadata = registry.Entities.Single(entity => entity.Name == "Product");
        Assert.Equal("category", productMetadata.EffectiveFields.Single(field => field.Name == "Category").Dimension);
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

        // YAML contributes topology and field-level semantics; host configuration retains persistence and model metadata concerns.
        var sku = product.Fields.Single(field => field.Name == "Sku");
        Assert.Contains(sku.EffectiveAliases, alias => alias.Name == "PartNumber");
        Assert.Contains(sku.EffectiveConstraints, constraint => constraint.Kind == Foundgine.Core.Semantic.SemanticConstraintKind.Pattern
            && constraint.Value == (productVersion == 1 ? "^[A-Z0-9-]{3,32}$" : "^[A-Z0-9-]{3,64}$"));
        var safetyStock = product.Fields.Single(field => field.Name == "SafetyStock");
        Assert.Equal(Foundgine.Core.Semantic.SemanticFieldCapabilities.Default | Foundgine.Core.Semantic.SemanticFieldCapabilities.Writable,
            safetyStock.Capabilities);
        var stockRange = Assert.Single(safetyStock.EffectiveConstraints, constraint => constraint.Kind == Foundgine.Core.Semantic.SemanticConstraintKind.Range);
        Assert.Equal(0m, stockRange.Minimum);
        Assert.Equal(productVersion == 1 ? null : 100000m, stockRange.Maximum);
    }

    [Fact]
    public void Authorization_contract_is_loaded_from_yaml_and_contains_the_expected_role_boundary()
    {
        var compilation = FoundgineYamlConfigurationCompiler.CompileEmbedded(
            typeof(SupplyChainModel).Assembly, "Foundgine.SupplyChain.Advanced.Yaml.Configuration.", "advanced.yaml");
        var authorization = compilation.Document["authorization"]!;
        Assert.Equal("SupplyChainActor", authorization["actor"]!["type"]!.GetValue<string>());
        Assert.Equal("tenant_id", authorization["actor"]!["claims"]!["TenantId"]!.GetValue<string>());
        Assert.Contains(authorization["claimScopes"]!.AsArray(), scope => scope!["entity"]!.GetValue<string>() == "InventoryLot");
        Assert.Contains(authorization["roles"]!["SupplyChainManager"]!["update"]!.AsArray(), entity => entity!.GetValue<string>() == "Product");
        Assert.Equal("^CHG-\\d{4,}$", authorization["roles"]!["SupplyChainManager"]!["capabilities"]!["InventoryLot"]!["inventory.reconcile"]!["evidence"]!["change_ticket"]!["pattern"]!.GetValue<string>());
    }

    [Fact]
    public void Yaml_integration_plan_covers_all_advanced_supply_chain_models()
    {
        var compilation = FoundgineYamlConfigurationCompiler.CompileEmbedded(
            typeof(SupplyChainModel).Assembly, "Foundgine.SupplyChain.Advanced.Yaml.Configuration.", "advanced.yaml");
        var plan = FoundgineYamlIntegrationCompiler.Compile(compilation,
            new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) { ["Product"] = "v1" });

        Assert.Equal(17, plan.DatabaseSources.Count);
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "Product" && source.Table == "products");
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "ProductComponent" && source.Table == "product_components");
        Assert.Contains(plan.DatabaseSources, source => source.ModelName == "InventoryLot" && source.Table == "inventory");
    }
}
