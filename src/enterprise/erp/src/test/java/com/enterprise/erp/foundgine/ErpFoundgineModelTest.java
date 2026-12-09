package com.enterprise.erp.foundgine;

import static org.assertj.core.api.Assertions.assertThat;

import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The YAML-backed model compiles into one registry: six entities plus semantic and integration relationships. No database needed. */
class ErpFoundgineModelTest {
    @Test
    void buildsRegistryWithAllSingleKeyEntities() {
        MetadataRegistry registry = new ErpFoundgineModel().build();

        List<String> names = new ArrayList<>();
        for (EntityMetadata entity : registry.entities()) names.add(entity.name());

        assertThat(names).containsExactlyInAnyOrder("Customer", "SalesOrder", "Return", "Shipment", "Invoice", "Payment");
    }

    @Test
    void yamlOwnsEntityAliasesAndSemanticRelationshipsInTheRegistry() {
        MetadataRegistry registry = new ErpFoundgineModel().build();
        assertThat(registry.getIntegrationMetadata("ERP", "3.4.7").databaseSources()).hasSize(6);
        var semantic = SemanticModelDiscovery.fromMetadata(registry).build();

        assertThat(semantic.entities()).hasSize(6);
        assertThat(semantic.resolveEntity("Customer").effectiveAliases())
                .anyMatch(alias -> alias.name().equals("Account") && alias.weight() == 90);
        assertThat(semantic.resolveEntity("SalesOrder").effectiveAliases())
                .anyMatch(alias -> alias.name().equals("Order"));
        assertThat(semantic.resolveEntity("SalesOrder").relationships())
                .anyMatch(relationship -> relationship.name().equals("shipments"));
        assertThat(semantic.resolveEntity("Invoice").relationships())
                .anyMatch(relationship -> relationship.name().equals("payments"));
    }

    @Test
    void declaresEachRelationship() {
        MetadataRegistry registry = new ErpFoundgineModel().build();
        int relationships = registry.getIntegrationMetadata("ERP", "3.4.7").models().stream()
                .mapToInt(model -> model.relationships().size()).sum();

        // customer->orders, order->{shipments,invoices,payments,returns,customer}, return/shipment/invoice/payment->order,
        // invoice->payments, payment->invoice
        assertThat(relationships).isEqualTo(12);
    }
}
