package com.foundgine.samples.supplychain.advanced.yaml;

import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class YamlConfigurationTest {
    @Test
    void yamlOverlayIsAppliedToTheExistingMetadataPipelineForBothProductVersions() {
        var registryV1 = new SupplyChainFoundgineModel(1).build();
        var registryV2 = new SupplyChainFoundgineModel(2).build();
        var integration = registryV1.getIntegrationMetadata("SupplyChainAdvanced", "3.5.1");
        assertEquals(17, integration.databaseSources().size());
        var supplierJoin = integration.models().stream().filter(model -> model.name().equals("PurchaseOrder"))
                .findFirst().orElseThrow().relationships().stream()
                .filter(relationship -> relationship.name().equals("supplier")).findFirst().orElseThrow();
        assertEquals("SupplierId", supplierJoin.sourceProperty());
        assertEquals("Id", supplierJoin.targetProperty());
        var v1 = SemanticModelDiscovery.fromMetadata(registryV1).build();
        var v2 = SemanticModelDiscovery.fromMetadata(registryV2).build();
        var productV1 = v1.resolveEntity("Product");
        var productV2 = v2.resolveEntity("Product");

        assertTrue(productV1.effectiveAliases().stream().anyMatch(alias -> alias.name().equals("Item")));
        assertTrue(productV1.effectiveAliases().stream().anyMatch(alias -> alias.name().equals("Item2")));
        assertFalse(productV1.effectiveAliases().stream().anyMatch(alias -> alias.name().equals("Goods")));
        assertTrue(productV2.effectiveAliases().stream().anyMatch(alias -> alias.name().equals("Goods")));
        assertEquals(95, v1.resolveEntity("Supplier").effectiveAliases().stream()
                .filter(alias -> alias.name().equals("Vendor")).findFirst().orElseThrow().weight());
        assertEquals(100, v1.resolveEntity("PurchaseOrder").effectiveAliases().stream()
                .filter(alias -> alias.name().equals("PO")).findFirst().orElseThrow().weight());
        assertTrue(productV1.relationships().stream().anyMatch(relationship -> relationship.name().equals("components")));
        assertTrue(v1.resolveEntity("Supplier").relationships().stream().anyMatch(relationship -> relationship.name().equals("purchaseOrders")));
        assertEquals(85, v1.resolveEntity("PurchaseOrder").relationships().stream()
                .filter(relationship -> relationship.name().equals("supplier")).findFirst().orElseThrow()
                .effectiveAliases().stream().filter(alias -> alias.name().equals("vendor")).findFirst().orElseThrow().weight());
        var skuV1 = productV1.fields().stream().filter(field -> field.name().equals("Sku")).findFirst().orElseThrow();
        var skuV2 = productV2.fields().stream().filter(field -> field.name().equals("Sku")).findFirst().orElseThrow();
        assertTrue(skuV1.effectiveAliases().stream().anyMatch(alias -> alias.name().equals("PartNumber")));
        assertTrue(skuV1.effectiveConstraints().stream().anyMatch(c -> c.kind().name().equals("PATTERN") && c.value().equals("^[A-Z0-9-]{3,32}$")));
        assertTrue(skuV2.effectiveConstraints().stream().anyMatch(c -> c.kind().name().equals("PATTERN") && c.value().equals("^[A-Z0-9-]{3,64}$")));
        var category = productV1.fields().stream().filter(field -> field.name().equals("Category")).findFirst().orElseThrow();
        assertEquals((byte) (com.foundgine.core.semantic.SemanticFieldCapabilities.FILTERABLE
                | com.foundgine.core.semantic.SemanticFieldCapabilities.SORTABLE
                | com.foundgine.core.semantic.SemanticFieldCapabilities.SELECTABLE), category.capabilities());
        var safetyStock = productV2.fields().stream().filter(field -> field.name().equals("SafetyStock")).findFirst().orElseThrow();
        assertEquals((byte) (com.foundgine.core.semantic.SemanticFieldCapabilities.DEFAULT
                | com.foundgine.core.semantic.SemanticFieldCapabilities.WRITABLE), safetyStock.capabilities());
        assertTrue(safetyStock.effectiveConstraints().stream().anyMatch(c -> c.kind().name().equals("RANGE")
                && c.minimum().compareTo(java.math.BigDecimal.ZERO) == 0
                && c.maximum().compareTo(new java.math.BigDecimal("100000")) == 0));
    }

    @Test
    void authorizationYamlFragmentIsMergedIntoTheSharedContract() {
        var compilation = FoundgineYamlConfigurationCompiler.compileResource(getClass(), "/foundgine/advanced.yaml");
        var authorization = compilation.document().path("authorization");
        assertEquals("SupplyChainActor", authorization.path("actor").path("type").asText());
        assertTrue(authorization.path("roles").has("SupplyChainManager"));
        assertEquals("tenant_id", authorization.path("actor").path("claims").path("TenantId").asText());
    }

    @Test
    void yamlIntegrationPlanCoversAllAdvancedSupplyChainModels() {
        var compilation = FoundgineYamlConfigurationCompiler.compileResource(getClass(), "/foundgine/advanced.yaml");
        var plan = FoundgineYamlIntegrationCompiler.compile(compilation, Map.of("Product", "v1"));
        assertEquals(17, plan.databaseSources().size());
        assertTrue(plan.databaseSources().stream().anyMatch(source -> source.modelName().equals("Product") && source.table().equals("products")));
        assertTrue(plan.databaseSources().stream().anyMatch(source -> source.modelName().equals("ProductComponent") && source.table().equals("product_components")));
        assertTrue(plan.databaseSources().stream().anyMatch(source -> source.modelName().equals("InventoryLot") && source.table().equals("inventory")));
    }
}
