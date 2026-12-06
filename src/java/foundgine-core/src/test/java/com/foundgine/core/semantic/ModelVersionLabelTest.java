package com.foundgine.core.semantic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Mirrors ModelVersionLabelTests.cs: both SDKs apply one ASCII rule to model version labels. */
class ModelVersionLabelTest {
    @Test
    void validLabelsAreAcceptedAndSurroundingSpacesAreRemoved() {
        for (String label : List.of("v1", "V1", "2026-12", "release_1.2", "a"))
            assertEquals(label, ModelVersionLabel.normalize(label));
        assertEquals("v1", ModelVersionLabel.normalize("  v1  "));
        assertEquals("v1", ModelVersionLabel.tryNormalize("  v1  "));
    }

    @Test
    void aLabelOfTheMaximumLengthIsAcceptedAndOneMoreIsNot() {
        String max = "x".repeat(ModelVersionLabel.MAX_LENGTH);
        assertEquals(max, ModelVersionLabel.normalize(max));
        assertThrows(IllegalArgumentException.class, () -> ModelVersionLabel.normalize(max + "x"));
    }

    @Test
    void labelsOutsideTheAsciiRuleAreRejected() {
        List<String> invalid = List.of("", "   ", "-v1", ".v1", "_v1", "v 1", "v\n1", "v1\t", "\tv1",
                " v1", "vé1", "v１", "vİ", "v/1", "v:1", "../v1", "v1;v2");
        for (String label : invalid) {
            assertThrows(IllegalArgumentException.class, () -> ModelVersionLabel.normalize(label), label);
            assertNull(ModelVersionLabel.tryNormalize(label), label);
        }
    }

    @Test
    void nullIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModelVersionLabel.normalize(null));
        assertNull(ModelVersionLabel.tryNormalize(null));
    }

    @Test
    void semanticModelAppliesTheSameRule() {
        var model = new SemanticModel(java.util.Map.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> model.withVersionLabel("v 1"));
        assertThrows(IllegalArgumentException.class, () -> model.withVersionLabel("vé1"));
        assertEquals("v1", model.withVersionLabel(" v1 ").versionLabel().orElseThrow());
    }
}
