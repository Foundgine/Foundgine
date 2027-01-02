package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;
import org.junit.jupiter.api.Test;

/** Product contract versions are declared once in the fluent Product configuration and carried by metadata. */
class FluentProductOverlayTest {
    private static String fluentFingerprint(int version) {
        return SemanticModelDiscovery.fromMetadata(new SupplyChainFoundgineModel(version).build())
                .build().contractFingerprint();
    }

    @Test
    void metadataCarriesTheConfiguredProductOverlayForEachVersion() {
        assertEquals(1, new SupplyChainFoundgineModel(1).build().semanticOverlays().size());
        assertEquals(1, new SupplyChainFoundgineModel(2).build().semanticOverlays().size());
        assertNotEquals(fluentFingerprint(1), fluentFingerprint(2));
    }

    @Test
    void unsupportedVersionIsRejectedWhenTheModelIsBuilt() {
        assertThrows(IllegalArgumentException.class, () -> new SupplyChainFoundgineModel(3).build());
        assertThrows(IllegalArgumentException.class, () -> new SupplyChainFoundgineModel(0).build());
    }
}
