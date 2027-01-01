package com.foundgine.core.semantic.resolution.clarification;

import java.util.List;

/** Disclosure-safe projection of internal grounding evidence. */
public record ClarificationProjection(boolean requiresClarification, String prompt, List<ClarificationChoice> choices) {
    public ClarificationProjection {
        choices = choices == null ? List.of() : List.copyOf(choices);
    }
}
