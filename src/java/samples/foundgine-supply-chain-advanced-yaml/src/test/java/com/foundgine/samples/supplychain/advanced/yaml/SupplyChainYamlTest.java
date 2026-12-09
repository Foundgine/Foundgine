package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SupplyChainYamlTest {
    @Test
    void contractCompilesToTheFullSemanticModel() {
        var contract = SupplyChainYamlHost.compile(1);
        assertEquals("SupplyChainAdvancedYaml", contract.activation().domainName());
        assertEquals("1.0.0", contract.activation().domainVersion());
        assertTrue(contract.compilation().fingerprint().matches("[0-9a-f]{64}"));
        assertEquals(17, contract.semanticModel().entities().size());
        assertEquals(34, contract.semanticModel().entities().stream().mapToInt(e -> e.relationships().size()).sum());
        assertEquals("1.0.0", contract.semanticModel().versionLabel().orElseThrow());
    }

    @Test
    void identitiesAliasesAndRelationshipAliasesComeFromYaml() {
        var model = SupplyChainYamlHost.compile(1).semanticModel();
        var supplier = model.resolveEntity("Supplier");
        var purchaseOrder = model.resolveEntity("PurchaseOrder");
        var component = model.resolveEntity("ProductComponent");

        assertEquals(95, weight(supplier.effectiveAliases(), "Vendor"));
        assertEquals(90, weight(supplier.effectiveAliases(), "Seller"));
        assertEquals(100, weight(purchaseOrder.effectiveAliases(), "PO"));
        var supplierRelationship = purchaseOrder.relationships().stream()
                .filter(r -> r.name().equals("supplier")).findFirst().orElseThrow();
        assertEquals(85, supplierRelationship.aliases().stream()
                .filter(a -> a.name().equals("vendor")).findFirst().orElseThrow().weight());
        assertEquals("ParentProductId", component.identity().name());
        assertEquals("internal", supplier.fields().stream()
                .filter(f -> f.name().equals("TenantId")).findFirst().orElseThrow().classification());
        assertEquals(Boolean.TRUE, component.fields().stream()
                .filter(f -> f.name().equals("EffectiveFrom")).findFirst().orElseThrow().nullableOverride());
    }

    @ParameterizedTest
    @CsvSource({"1,false", "2,true"})
    void productVersionIsSelectedExplicitly(int version, boolean hasGoodsAlias) {
        var product = SupplyChainYamlHost.compile(version).semanticModel().resolveEntity("Product");
        assertTrue(product.effectiveAliases().stream().anyMatch(a -> a.name().equals("Item")));
        assertEquals(hasGoodsAlias, product.effectiveAliases().stream().anyMatch(a -> a.name().equals("Goods")));
    }

    @Test
    void unsupportedProductVersionFailsInsteadOfFallingBack() {
        assertThrows(IllegalArgumentException.class, () -> SupplyChainYamlHost.compile(3));
    }

    @Test
    void integrationPlanBindsEveryModelToTheDatabaseWithColumnMappings() {
        var integration = SupplyChainYamlHost.compile(1).integration();
        assertEquals(17, integration.databaseSources().size());
        assertTrue(integration.databaseSources().stream().allMatch(s -> s.connectionRef().equals("supplychain-postgres")));
        var lot = integration.databaseSources().stream().filter(s -> s.modelName().equals("InventoryLot")).findFirst().orElseThrow();
        assertEquals("inventory", lot.table());
        assertEquals("on_hand", lot.propertyMappings().get("OnHand"));
        assertEquals(List.of("lot_id"), lot.key());
        var product = integration.databaseSources().stream().filter(s -> s.modelName().equals("Product")).findFirst().orElseThrow();
        assertEquals("product_name", product.propertyMappings().get("Name"));
        var component = integration.databaseSources().stream().filter(s -> s.modelName().equals("ProductComponent")).findFirst().orElseThrow();
        assertEquals(List.of("parent_product_id"), component.key());
    }

    @Test
    void operationsAndReadSecurityAreDeclaredInYaml() {
        var contract = SupplyChainYamlHost.compile(1);
        assertEquals(27, contract.integration().operations().size());
        assertTrue(contract.integration().operations().stream()
                .anyMatch(o -> o.id().equals("inventorylot.delete") && o.type().equals("delete")));
        assertTrue(contract.integration().operations().stream()
                .anyMatch(o -> o.id().equals("supplier.read") && "5s".equals(o.timeout())));
        var secured = contract.integrationMetadata().models().stream()
                .filter(m -> m.tenantRequired()).toList();
        assertEquals(List.of("Company", "Supplier", "Warehouse"),
                secured.stream().map(m -> m.name()).sorted().toList());
        for (var model : secured) {
            assertTrue(model.readRequiredClaims().contains("tenant_id"));
            assertTrue(model.policyRefs().contains("same-tenant"));
        }
    }

    @Test
    void registryCarriesTheOverlayAndIntegrationMetadata() {
        var registry = SupplyChainYamlHost.buildRegistry(2);
        assertEquals(1, registry.semanticOverlays().size());
        assertEquals(17, registry.getIntegrationMetadata("SupplyChainAdvancedYaml", "1.0.0").databaseSources().size());
        assertEquals("1.0.0", SupplyChainYamlHost.createCatalog(2).defaultLabel());
    }

    private static int weight(List<com.foundgine.core.semantic.SemanticAlias> aliases, String name) {
        return aliases.stream().filter(a -> a.name().equals(name)).findFirst().orElseThrow().weight();
    }
}
