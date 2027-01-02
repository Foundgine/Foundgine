package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import com.foundgine.core.semantic.SemanticModelBuilder;
import com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel;
import org.junit.jupiter.api.Test;

/** Tests the generated semantic model and the generic model-builder API independently. */
class SemanticModelBuilderTests {
    @Test
    void generatedModelContainsFluentConfiguredEntitiesAndIsFrozen() {
        var model = SupplyChainSemanticModel.MODEL;
        assertTrue(model.entities().stream().anyMatch(e -> e.name().equals("Product")));
        assertTrue(model.entities().stream().anyMatch(e -> e.name().equals("ProductComponent")));
        assertTrue(model.entities().stream().anyMatch(e -> e.name().equals("Supplier")));
        assertEquals(17, model.entities().size());
        assertTrue(model.isFrozen());
        assertNotNull(model.createSnapshot());
    }

    @Test
    void untypedSemanticEntitiesDoNotRequireClrModel() {
        var entityId = EntityId.create("IntentOnly");
        var fieldId = FieldId.create("IntentOnly", "ExternalId");
        var model = new SemanticModelBuilder()
                .entity(entityId, "IntentOnly", e -> e.identity(fieldId, "ExternalId")
                        .field(fieldId, "ExternalId", String.class, null, SemanticFieldCapabilities.DEFAULT)
                        .alias("intent-only"))
                .build();
        var entity = model.get(entityId);
        assertNull(entity.modelType());
        assertEquals("ExternalId", entity.identity().name());
        assertTrue(entity.effectiveAliases().stream().anyMatch(a -> a.name().equals("intent-only")));
    }
}
