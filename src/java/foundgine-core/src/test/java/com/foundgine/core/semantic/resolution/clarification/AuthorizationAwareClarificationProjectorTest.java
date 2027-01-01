package com.foundgine.core.semantic.resolution.clarification;

import com.foundgine.core.semantic.resolution.GroundingDecision;
import com.foundgine.core.semantic.resolution.GroundingInterpretation;
import com.foundgine.core.semantic.resolution.GroundingOutcome;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AuthorizationAwareClarificationProjectorTest {
    private static GroundingInterpretation candidate(String signature) {
        return new GroundingInterpretation(List.of(), 0.9, null, signature, null);
    }

    @Test
    void hiddenInterpretationsAreNeitherProjectedNorLabelled() {
        var visible = candidate("visible-internal-signature");
        var hidden = candidate("secret-customer-field-signature");
        var decision = new GroundingDecision("customer", GroundingOutcome.REQUIRES_CLARIFICATION,
                null, List.of(visible, hidden), "internal reason", List.of());
        var labelled = new ArrayList<GroundingInterpretation>();

        var projection = AuthorizationAwareClarificationProjector.project(decision,
                item -> item == visible, item -> { labelled.add(item); return "Customer records"; });

        assertTrue(projection.requiresClarification());
        assertEquals(1, projection.choices().size());
        assertEquals("Customer records", projection.choices().getFirst().label());
        assertEquals("choice-1", projection.choices().getFirst().id());
        assertEquals(List.of(visible), labelled);
        assertFalse(projection.prompt().contains("secret"));
        assertFalse(projection.prompt().contains("signature"));
    }

    @Test
    void noDisclosableInterpretationsProducesNoPrompt() {
        var decision = new GroundingDecision("customer", GroundingOutcome.REQUIRES_CLARIFICATION,
                null, List.of(candidate("hidden")), "internal", List.of());
        var projection = AuthorizationAwareClarificationProjector.project(decision, item -> false,
                item -> { throw new AssertionError("Hidden candidate must not be labelled"); });
        assertFalse(projection.requiresClarification());
        assertTrue(projection.choices().isEmpty());
    }

    @Test
    void nonClarificationOutcomeIsNotProjected() {
        var decision = new GroundingDecision("customer", GroundingOutcome.COMMITTED,
                candidate("committed"), List.of(), "internal", List.of());
        var projection = AuthorizationAwareClarificationProjector.project(decision,
                item -> { throw new AssertionError("Authorization callback must not run"); },
                item -> { throw new AssertionError("Label callback must not run"); });
        assertFalse(projection.requiresClarification());
    }
}
