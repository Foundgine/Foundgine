package com.foundgine.samples.supplychain.advanced;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.SemanticModelBuilder;
import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import com.foundgine.samples.supplychain.advanced.model.SupplyChainFoundgineModel;
import com.foundgine.samples.supplychain.advanced.semantics.ManualSupplyChainSemanticModel;
import org.junit.jupiter.api.Test;

/**
 * The Product contract is declared inline in the fluent model ({@code ProductConfiguration}), the same design as the
 * C# {@code ConfigureProductV1()} / {@code ConfigureProductV2()}. The standalone {@link ManualSupplyChainSemanticModel}
 * stays as the equivalent {@code SemanticModelBuilder} form, and the two must describe the same contract.
 */
class FluentProductOverlayTest {
    private static String standaloneFingerprint(int version) {
        var structure = new SupplyChainFoundgineModel(version).build();
        return new SemanticModelBuilder()
                .importModel(SemanticModelDiscovery.discover(structure))
                .overlay(ManualSupplyChainSemanticModel.build(version))
                .build()
                .contractFingerprint();
    }

    private static String fluentFingerprint(int version) {
        return SemanticModelDiscovery.fromMetadata(new SupplyChainFoundgineModel(version).build())
                .build()
                .contractFingerprint();
    }

    @Test
    void theFluentOverlayDescribesTheSameContractAsTheStandaloneManualOverlay() {
        assertEquals(standaloneFingerprint(1), fluentFingerprint(1));
        assertEquals(standaloneFingerprint(2), fluentFingerprint(2));
    }

    @Test
    void theMetadataCarriesTheOverlayOfItsVersion() {
        assertEquals(1, new SupplyChainFoundgineModel(1).build().semanticOverlays().size());
        assertEquals(1, new SupplyChainFoundgineModel(2).build().semanticOverlays().size());
        assertNotEquals(fluentFingerprint(1), fluentFingerprint(2));
    }

    @Test
    void anUnsupportedVersionIsRejectedWhenTheModelIsBuilt() {
        assertThrows(IllegalArgumentException.class, () -> new SupplyChainFoundgineModel(3).build());
        assertThrows(IllegalArgumentException.class, () -> new SupplyChainFoundgineModel(0).build());
    }
}
