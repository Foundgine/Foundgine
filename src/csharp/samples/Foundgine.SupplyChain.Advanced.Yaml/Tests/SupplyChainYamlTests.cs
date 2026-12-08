using Foundgine.Runtime.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Tests;

public sealed class SupplyChainYamlTests
{
    [Fact]
    public void Contract_compiles_to_the_full_semantic_model()
    {
        var contract = SupplyChainYamlHost.Compile(1);
        Assert.Equal("SupplyChainAdvancedYaml", contract.Activation.DomainName);
        Assert.Equal("1.0.0", contract.Activation.DomainVersion);
        Assert.Matches("^[0-9a-f]{64}$", contract.Compilation.Fingerprint);
        Assert.Equal(17, contract.SemanticModel.Entities.Count);
        Assert.Equal(34, contract.SemanticModel.Entities.Sum(entity => entity.Relationships.Count));
        Assert.Equal("1.0.0", contract.SemanticModel.VersionLabel);
    }

    [Fact]
    public void Identities_aliases_and_relationship_aliases_come_from_yaml()
    {
        var model = SupplyChainYamlHost.Compile(1).SemanticModel;
        var supplier = model.Entities.Single(entity => entity.Name == "Supplier");
        var purchaseOrder = model.Entities.Single(entity => entity.Name == "PurchaseOrder");
        var component = model.Entities.Single(entity => entity.Name == "ProductComponent");

        Assert.Equal(95, supplier.EffectiveAliases.Single(alias => alias.Name == "Vendor").Weight);
        Assert.Equal(90, supplier.EffectiveAliases.Single(alias => alias.Name == "Seller").Weight);
        Assert.Equal(100, purchaseOrder.EffectiveAliases.Single(alias => alias.Name == "PO").Weight);
        Assert.Equal(85, purchaseOrder.Relationships.Single(relationship => relationship.Name == "supplier")
            .EffectiveAliases.Single(alias => alias.Name == "vendor").Weight);
        Assert.Equal("ParentProductId", component.Identity.Name);
        Assert.Equal("internal", supplier.Fields.Single(field => field.Name == "TenantId").Classification);
        Assert.True(component.Fields.Single(field => field.Name == "EffectiveFrom").NullableOverride);
    }

    [Theory]
    [InlineData(1, false)]
    [InlineData(2, true)]
    public void Product_version_is_selected_explicitly(int version, bool hasGoodsAlias)
    {
        var product = SupplyChainYamlHost.Compile(version).SemanticModel.Entities.Single(entity => entity.Name == "Product");
        Assert.Contains(product.EffectiveAliases, alias => alias.Name == "Item");
        Assert.Equal(hasGoodsAlias, product.EffectiveAliases.Any(alias => alias.Name == "Goods"));
    }

    [Fact]
    public void Unsupported_product_version_fails_instead_of_falling_back()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => SupplyChainYamlHost.Compile(3));
    }

    [Fact]
    public void Integration_plan_binds_every_model_to_the_database_with_column_mappings()
    {
        var integration = SupplyChainYamlHost.Compile(1).Integration;
        Assert.Equal(17, integration.DatabaseSources.Count);
        Assert.All(integration.DatabaseSources, source => Assert.Equal("supplychain-postgres", source.ConnectionRef));
        var lot = integration.DatabaseSources.Single(source => source.ModelName == "InventoryLot");
        Assert.Equal("inventory", lot.Table);
        Assert.Equal("on_hand", lot.PropertyMappings["OnHand"]);
        Assert.Equal(new[] { "lot_id" }, lot.Key);
        Assert.Equal("product_name", integration.DatabaseSources.Single(source => source.ModelName == "Product").PropertyMappings["Name"]);
        Assert.Equal(new[] { "parent_product_id" }, integration.DatabaseSources.Single(source => source.ModelName == "ProductComponent").Key);
    }

    [Fact]
    public void Operations_and_read_security_are_declared_in_yaml()
    {
        var contract = SupplyChainYamlHost.Compile(1);
        Assert.Equal(27, contract.Integration.Operations.Count);
        Assert.Contains(contract.Integration.Operations, operation => operation.Id == "inventorylot.delete" && operation.Type == "delete");
        Assert.Contains(contract.Integration.Operations, operation => operation.Id == "supplier.read" && operation.Timeout == "5s");
        var secured = contract.IntegrationMetadata.Models.Where(model => model.TenantRequired).Select(model => model.Name).Order().ToArray();
        Assert.Equal(new[] { "Company", "Supplier", "Warehouse" }, secured);
        Assert.All(contract.IntegrationMetadata.Models.Where(model => model.TenantRequired), model =>
        {
            Assert.Contains("tenant_id", model.ReadRequiredClaims);
            Assert.Contains("same-tenant", model.PolicyRefs);
        });
    }

    [Fact]
    public void Registry_carries_the_overlay_and_integration_metadata()
    {
        var registry = SupplyChainYamlHost.BuildRegistry(2);
        Assert.Single(registry.SemanticOverlays);
        var integration = registry.GetIntegrationMetadata("SupplyChainAdvancedYaml", "1.0.0");
        Assert.Equal(17, integration.DatabaseSources.Count);
        Assert.Equal("1.0.0", SupplyChainYamlHost.CreateCatalog(2).DefaultLabel);
    }
}
