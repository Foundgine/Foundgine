package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link Shipment}: semantic relationships, persistence and the model-to-storage map. */
final class ShipmentConfiguration {
    private ShipmentConfiguration() {}

    static FoundgineModelRegistrar configureShipment(FoundgineModelRegistrar model) {
        return model
                .persistence(Shipment.class, p -> {
                    p.toTable("Shipment");
                    p.hasKey(Shipment::id);
                })
                .identityMap(Shipment.class);
    }
}
