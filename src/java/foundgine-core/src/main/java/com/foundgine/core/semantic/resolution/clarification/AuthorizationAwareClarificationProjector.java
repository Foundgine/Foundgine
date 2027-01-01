package com.foundgine.core.semantic.resolution.clarification;

import com.foundgine.core.semantic.resolution.GroundingDecision;
import com.foundgine.core.semantic.resolution.GroundingInterpretation;
import com.foundgine.core.semantic.resolution.GroundingOutcome;

import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Projects internal grounding interpretations into caller-visible choices. Authorization is
 * evaluated before the label callback. Labels must be application-authored, disclosure-safe
 * text and must not be derived from hidden semantic metadata. Scores, signatures, identifiers,
 * lexical evidence, and rejection counts are never projected.
 */
public final class AuthorizationAwareClarificationProjector {
    private AuthorizationAwareClarificationProjector() { }

    public static ClarificationProjection project(
            GroundingDecision decision,
            Predicate<GroundingInterpretation> canDisclose,
            Function<GroundingInterpretation, String> safeLabel) {
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(canDisclose, "canDisclose");
        Objects.requireNonNull(safeLabel, "safeLabel");
        if (decision.outcome() != GroundingOutcome.REQUIRES_CLARIFICATION)
            return new ClarificationProjection(false, "", java.util.List.of());

        var visible = new ArrayList<ClarificationChoice>();
        for (var interpretation : decision.competingInterpretations()) {
            if (!canDisclose.test(interpretation)) continue;
            var label = safeLabel.apply(interpretation);
            if (label == null || label.isBlank())
                throw new IllegalStateException("A disclosed clarification choice requires a non-empty safe label.");
            visible.add(new ClarificationChoice("choice-" + (visible.size() + 1), label));
        }
        return visible.isEmpty()
                ? new ClarificationProjection(false, "", java.util.List.of())
                : new ClarificationProjection(true, "Which of these options did you mean?", visible);
    }
}
