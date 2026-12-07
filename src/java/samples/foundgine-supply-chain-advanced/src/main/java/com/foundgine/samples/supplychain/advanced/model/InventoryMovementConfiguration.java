package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link InventoryMovement}: semantic relationships, persistence and the model-to-storage map. */
final class InventoryMovementConfiguration {
    private InventoryMovementConfiguration() {}

    static FoundgineModelRegistrar configureInventoryMovement(FoundgineModelRegistrar model) {
        return model
                .semantic(InventoryMovement.class, s -> s.isEvent(InventoryMovement::occurredAt))
                .persistence(InventoryMovement.class, p -> {
                    p.toTable("InventoryMovement");
                    p.hasKey(InventoryMovement::id);
                })
                .identityMap(InventoryMovement.class);
    }
}
