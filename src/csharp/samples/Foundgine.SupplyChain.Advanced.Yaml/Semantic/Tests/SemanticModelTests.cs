using Foundgine.SupplyChain.Advanced.Yaml.Semantics;
using Foundgine.SupplyChain.Advanced.Yaml.Application;
using Foundgine.SupplyChain.Advanced.Yaml.Authorization;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Capabilities;
using Foundgine.Runtime.Authorization;
using Xunit;
using Foundgine.Runtime.Capabilities;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

public sealed class SemanticModelTests
{
    [Fact]
    public void Model_contains_the_supply_chain_entities_and_key_relationships()
    {
        var model = SupplyChainSemanticModel.Build();

        Assert.Equal(17, model.Entities.Count);
        var product = model.Get(SupplyChainSemanticModel.Product);
        Assert.Equal("Product", product.Name);
        Assert.Contains(product.Relationships, r => r.Name == "components");

        var warehouse = model.Get(SupplyChainSemanticModel.Warehouse);
        Assert.Contains(warehouse.Relationships, r => r.Name == "inventory");
        Assert.Contains(warehouse.Relationships, r => r.Name == "businessUnit");

        var purchaseOrder = model.Get(SupplyChainSemanticModel.PurchaseOrder);
        Assert.Contains(purchaseOrder.Relationships, r => r.Name == "lines");
        Assert.Contains(purchaseOrder.Relationships, r => r.Name == "shipments");
    }

    [Fact]
    public void Manual_semantic_overlay_is_composed_into_the_complete_runtime_model()
    {
        var model = SupplyChainSemanticModel.Build();
        var product = model.Get(SupplyChainSemanticModel.Product);
        var component = model.Get(SupplyChainSemanticModel.ProductComponent);

        Assert.Equal(17, model.Entities.Count);
        Assert.Contains(product.EffectiveAliases, a => a.Name == "Item");
        Assert.Contains(product.EffectiveAliases, a => a.Name == "Item2");
        Assert.Contains(product.Fields.Single(x => x.Name == "Sku").EffectiveAliases, a => a.Name == "PartNumber");
        Assert.Contains(product.Fields.Single(x => x.Name == "Sku").EffectiveConstraints,
            c => c.Kind == SemanticConstraintKind.Pattern);
        Assert.True(product.Fields.Single(x => x.Name == "SafetyStock").Capabilities
            .HasFlag(SemanticFieldCapabilities.Writable));
        Assert.Contains(product.Relationships, r => r.Name == "components" && r.Target == component.Id);
        Assert.Contains(component.Relationships, r => r.Name == "componentProduct" && r.Target == product.Id);

        // Structural metadata remains the source of the canonical entity identity.
        Assert.Equal(new SupplyChainModel().Build().GetEntity(product.Id).EntityId, product.Id);
    }

    [Fact]
    public void Execution_limits_are_application_policy_not_generated_semantic_topology()
    {
        Assert.Equal(5, SupplyChainExecutionLimits.RecursiveBomMaxDepth);
        Assert.Equal(50, SupplyChainExecutionLimits.MaximumPageSize);
        Assert.Equal(10000, SupplyChainExecutionLimits.MaximumTraversalNodes);
    }
}


public sealed class FluentSampleAuthorizationDeclarationTests
{
    [Fact]
    public void Fluent_authorization_declaration_is_validated_with_the_semantic_model()
    {
        var authorization = new SupplyChainModel().BuildAuthorization();

        Assert.Contains(nameof(SupplyChainRole.Customer), authorization.Roles);
        Assert.Contains(nameof(SupplyChainRole.Analyst), authorization.Roles);
        Assert.Contains(nameof(SupplyChainRole.WarehouseOperator), authorization.Roles);
        Assert.Contains(nameof(SupplyChainRole.SupplyChainManager), authorization.Roles);
        Assert.Contains(authorization.Claims, claim => claim.Member == "TenantId" && claim.ClaimName == "tenant_id");
    }
}

public sealed class MetadataBackedAuthoringTests
{
    [Fact]
    public void Semantic_model_is_discovered_from_generated_structural_metadata()
    {
        var model = SupplyChainSemanticModel.Build();

        Assert.Equal(17, model.Entities.Count);
        Assert.Equal(17, SupplyChainSemanticModel.Metadata.Entities.Count());
        Assert.Equal(15, SupplyChainSemanticModel.Metadata.Relationships.Count());

        Assert.Equal("Product", model.Get(SupplyChainSemanticModel.Product).Name);
        Assert.Equal("PurchaseOrder", model.Get(SupplyChainSemanticModel.PurchaseOrder).Name);
        Assert.Equal("Shipment", model.Get(SupplyChainSemanticModel.Shipment).Name);
    }

    [Fact]
    public void Logical_traversal_is_authored_by_names_and_expands_over_discovered_relationships()
    {
        var model = SupplyChainSemanticModel.Build();
        var traversal = model.GetTraversal(SupplyChainSemanticModel.Product, "shipments");

        Assert.Equal("shipments", traversal.Name);
        Assert.Equal(3, traversal.Path.Count);
        Assert.Equal("purchaseOrderLines",
            model.Get(SupplyChainSemanticModel.Product).Relationships.Single(x => x.Id == traversal.Path[0]).Name);
        Assert.Equal("purchaseOrder",
            model.Get(SupplyChainSemanticModel.PurchaseOrderLine).Relationships.Single(x => x.Id == traversal.Path[1])
                .Name);
        Assert.Equal("shipments",
            model.Get(SupplyChainSemanticModel.PurchaseOrder).Relationships.Single(x => x.Id == traversal.Path[2])
                .Name);
    }


    [Fact]
    public void Multi_hop_supplier_incident_traversal_is_hidden_when_an_intermediate_entity_is_denied()
    {
        var model = SupplyChainSemanticModel.Build();
        var customer = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.Customer);
        var manager = SupplyChainAuthorization.Create("tenant-a", SupplyChainRole.SupplyChainManager);

        var customerCapabilities = SemanticCapabilityContractDiscovery.Describe(model, customer);
        var managerCapabilities = SemanticCapabilityContractDiscovery.Describe(model, manager);

        Assert.DoesNotContain(customerCapabilities.Capabilities, x =>
            x.Id.Equals("Product.supplierIncidents.traverse", StringComparison.OrdinalIgnoreCase));
        Assert.Contains(managerCapabilities.Capabilities, x =>
            x.Id.Equals("Product.supplierIncidents.traverse", StringComparison.OrdinalIgnoreCase));
    }

    [Fact]
    public void Authorization_resolves_fields_and_relationships_without_hard_coded_generated_ids()
    {
        Assert.Equal("RiskScore", SupplyChainSemanticModel.Model
            .Get(SupplyChainSemanticModel.Supplier).Fields
            .Single(x => x.Id == FoundgineAuthorizationModel.Supplier.SupplierRiskScore).Name);

        Assert.Equal("incidents", SupplyChainSemanticModel.Model
            .Get(SupplyChainSemanticModel.Supplier).Relationships
            .Single(x => x.Id == SupplyChainSemanticModel.Relationship("Supplier", "incidents")).Name);
    }
}

public sealed class FluentAuthorizationRuntimeParityTests
{
    private static System.Security.Claims.ClaimsPrincipal Principal(SupplyChainRole role, string tenant = "tenant-a")
    {
        var identity = new System.Security.Claims.ClaimsIdentity(
            [
                new System.Security.Claims.Claim(System.Security.Claims.ClaimTypes.Role, role.ToString()),
                new System.Security.Claims.Claim("tenant_id", tenant)
            ], "fluent-auth-test", "name", System.Security.Claims.ClaimTypes.Role);
        return new System.Security.Claims.ClaimsPrincipal(identity);
    }

    [Theory]
    [InlineData(SupplyChainRole.Customer)]
    [InlineData(SupplyChainRole.Analyst)]
    [InlineData(SupplyChainRole.WarehouseOperator)]
    [InlineData(SupplyChainRole.SupplyChainManager)]
    public void Runtime_adapter_preserves_fluent_entity_field_and_relationship_grants(SupplyChainRole role)
    {
        var authorization = new SupplyChainModel().BuildAuthorization();
        Assert.Contains(role.ToString(), authorization.Roles);
        var fluent = authorization.CreatePolicy(() => Principal(role));
        var adapted = SupplyChainAuthorization.Create("tenant-a", role);
        var model = SupplyChainSemanticModel.Model;

        foreach (var entity in model.Entities)
        {
            Assert.True(adapted.CanAccessEntity(entity.Id) == fluent.CanAccessEntity(entity.Id),
                $"Entity {entity.Name}, role {role}: fluent declaration and runtime adapter decisions differ.");
            if (!fluent.CanAccessEntity(entity.Id)) continue;
            foreach (var field in entity.Fields)
                Assert.True(adapted.CanAccessField(entity.Id, field.Id) == fluent.CanAccessField(entity.Id, field.Id),
                    $"Field {entity.Name}.{field.Name}, role {role}: fluent declaration and runtime adapter decisions differ.");
            foreach (var relationship in entity.Relationships)
                Assert.True(adapted.CanAccessRelationship(entity.Id, relationship.Id) ==
                    fluent.CanAccessRelationship(entity.Id, relationship.Id),
                    $"Relationship {entity.Name}.{relationship.Name}, role {role}: fluent declaration and runtime adapter decisions differ.");
        }
    }

    [Fact]
    public void Fluent_row_scope_requires_the_declared_tenant_claim_and_does_not_turn_into_unrestricted_access()
    {
        var authorization = new SupplyChainModel().BuildAuthorization();
        var missingTenant = new System.Security.Claims.ClaimsPrincipal(new System.Security.Claims.ClaimsIdentity(
            [new System.Security.Claims.Claim(System.Security.Claims.ClaimTypes.Role, "Analyst")],
            "fluent-auth-test", "name", System.Security.Claims.ClaimTypes.Role));
        var policy = authorization.CreatePolicy(() => missingTenant);

        Assert.NotNull(policy.GetPredicate(SupplyChainSemanticModel.Warehouse, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
        Assert.NotNull(policy.GetPredicate(SupplyChainSemanticModel.Supplier, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
        Assert.Contains("tenant_id", authorization.MissingClaimError(missingTenant));

        var valid = authorization.CreatePolicy(() => Principal(SupplyChainRole.Analyst));
        Assert.NotNull(valid.GetPredicate(SupplyChainSemanticModel.Warehouse, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
        Assert.NotNull(valid.GetPredicate(SupplyChainSemanticModel.Supplier, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
        Assert.Null(valid.GetPredicate(SupplyChainSemanticModel.Product, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
    }
    [Fact]
    public void Optional_multi_warehouse_scope_is_narrowing_and_empty_scope_fails_closed()
    {
        var twoWarehouses = SupplyChainAuthorization.Create(
            "tenant-a", SupplyChainRole.Analyst, claims: null, warehouseIds: new[] { "10", "20" });
        var predicate = twoWarehouses.GetPredicate(
            SupplyChainSemanticModel.Warehouse, Foundgine.Core.Abstractions.AuthorizationOperation.Read);
        Assert.NotNull(predicate);
        Assert.Equal(Foundgine.Core.Abstractions.AuthorizationPredicateKind.And, predicate.Kind);

        var noWarehouses = SupplyChainAuthorization.Create(
            "tenant-a", SupplyChainRole.Analyst, claims: null, warehouseIds: Array.Empty<string>());
        var deniedPredicate = noWarehouses.GetPredicate(
            SupplyChainSemanticModel.Warehouse, Foundgine.Core.Abstractions.AuthorizationOperation.Read);
        Assert.Equal(Foundgine.Core.Abstractions.AuthorizationPredicateKind.And, deniedPredicate?.Kind);
        Assert.Equal("false", deniedPredicate?.Right?.Value);
    }

    [Theory]
    [InlineData(SupplyChainRole.Analyst)]
    [InlineData(SupplyChainRole.WarehouseOperator)]
    [InlineData(SupplyChainRole.SupplyChainManager)]
    public void Read_intent_runtime_policy_uses_fluent_grants_and_denies_writes(SupplyChainRole role)
    {
        var policy = SupplyChainAuthorization.CreateReadPolicy("tenant-a", role);

        Assert.True(policy.CanAccessEntity(SupplyChainSemanticModel.Product));
        Assert.NotNull(policy.GetPredicate(SupplyChainSemanticModel.Warehouse, Foundgine.Core.Abstractions.AuthorizationOperation.Read));
        Assert.False(policy.CanWriteEntity(SupplyChainSemanticModel.InventoryLot));
        Assert.False(policy.GetEntityAccess(SupplyChainSemanticModel.InventoryLot,
            Foundgine.Core.Abstractions.AuthorizationOperation.Write).IsAllowed);
    }

}
