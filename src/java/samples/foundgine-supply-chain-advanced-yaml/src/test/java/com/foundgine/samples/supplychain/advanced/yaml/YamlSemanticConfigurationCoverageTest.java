package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.semantic.metadata.ModelMetadata;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/** Guards the YAML-generated semantic configuration that the Advanced sample relies on. */
class YamlSemanticConfigurationCoverageTest {
    @Test
    void supplierModelCarriesItsConfiguredMinimumAliasEvidenceWeight() {
        var registry = new SupplyChainFoundgineModel().build();
        ModelMetadata supplier = StreamSupport.stream(registry.models().spliterator(), false)
                .filter(model -> model.name().equals("Supplier"))
                .findFirst()
                .orElseThrow();

        assertEquals(80, supplier.minimumWeight());
        // Entity aliases are YAML-owned: the semantic model carries Vendor (see the field-alias test below).
        var semanticSupplier = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL.get(
                com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.SUPPLIER);
        assertTrue(semanticSupplier.effectiveAliases().stream()
                .anyMatch(alias -> alias.name().equals("Vendor") && alias.weight() == 95));
    }

    @Test
    void supplierFieldAliasIsConfiguredIndependentlyFromEntityAliasEvidence() {
        var model = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL;
        var supplier = model.get(com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.SUPPLIER);
        var country = supplier.fields().stream()
                .filter(field -> field.name().equals("Country"))
                .findFirst()
                .orElseThrow();

        assertEquals(85, country.effectiveAliases().stream()
                .filter(alias -> alias.name().equals("State"))
                .findFirst()
                .orElseThrow()
                .weight());
        var supplierName = supplier.fields().stream()
                .filter(field -> field.name().equals("Name"))
                .findFirst()
                .orElseThrow();
        assertEquals(80, supplierName.effectiveAliases().stream()
                .filter(alias -> alias.name().equals("TradingName"))
                .findFirst()
                .orElseThrow()
                .weight());
        assertTrue(supplier.effectiveAliases().stream()
                .anyMatch(alias -> alias.name().equals("Vendor") && alias.weight() == 95));
    }

    @Test
    void productCategoryCapabilitiesMatchTheCSharpContract() {
        var model = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL;
        var product = model.get(com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.PRODUCT);
        var category = product.fields().stream()
                .filter(field -> field.name().equals("Category"))
                .findFirst()
                .orElseThrow();
        assertEquals((byte) (com.foundgine.core.semantic.SemanticFieldCapabilities.FILTERABLE
                | com.foundgine.core.semantic.SemanticFieldCapabilities.SORTABLE
                | com.foundgine.core.semantic.SemanticFieldCapabilities.SELECTABLE), category.capabilities());
    }

    @Test
    void purchaseOrderRelationshipAliasIsConfiguredOnTheRelationshipNotTheEntity() {
        var model = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL;
        var purchaseOrder = model.get(com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.PURCHASE_ORDER);
        var supplierRelationship = purchaseOrder.relationships().stream()
                .filter(relationship -> relationship.name().equals("supplier"))
                .findFirst()
                .orElseThrow();

        assertEquals(85, supplierRelationship.effectiveAliases().stream()
                .filter(alias -> alias.name().equals("vendor"))
                .findFirst()
                .orElseThrow()
                .weight());
        assertTrue(purchaseOrder.effectiveAliases().stream()
                .anyMatch(alias -> alias.name().equals("PO") && alias.weight() == 100));
    }
    @Test
    void purchaseOrderFieldAliasesAreWeightedInYaml() {
        var model = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL;
        var purchaseOrder = model.get(com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.PURCHASE_ORDER);
        var expectedArrival = purchaseOrder.fields().stream()
                .filter(field -> field.name().equals("ExpectedArrival"))
                .findFirst().orElseThrow();
        assertEquals(90, expectedArrival.effectiveAliases().stream()
                .filter(alias -> alias.name().equals("DueDate"))
                .findFirst().orElseThrow().weight());
        // SupplierId is a join-key-only property (semantic: false). The YAML overlay neither creates nor replaces it,
        // so the field discovered from the host's identity map stays untouched (see yaml-configuration-v1-implementation.md,
        // "Integration-only join properties"). The weighted "vendor" alias lives on the supplier relationship.
        var supplierId = purchaseOrder.fields().stream()
                .filter(field -> field.name().equals("SupplierId"))
                .findFirst().orElseThrow();
        assertTrue(supplierId.effectiveAliases().isEmpty());
        var supplier = purchaseOrder.relationships().stream()
                .filter(relationship -> relationship.name().equals("supplier"))
                .findFirst().orElseThrow();
        assertEquals(85, supplier.effectiveAliases().stream()
                .filter(alias -> alias.name().equals("vendor"))
                .findFirst().orElseThrow().weight());
    }

    @Test
    void productComponentQuantityInvariantIsMaterializedFromYaml() {
        var model = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.MODEL;
        var component = model.get(com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.COMPONENT);
        var quantity = component.fields().stream()
                .filter(field -> field.name().equals("QuantityPerParent"))
                .findFirst().orElseThrow();
        assertEquals((byte) (com.foundgine.core.semantic.SemanticFieldCapabilities.DEFAULT
                | com.foundgine.core.semantic.SemanticFieldCapabilities.WRITABLE), quantity.capabilities());
        assertTrue(quantity.effectiveConstraints().stream().anyMatch(constraint -> constraint.kind()
                == com.foundgine.core.semantic.SemanticConstraintKind.RANGE));
    }

}
