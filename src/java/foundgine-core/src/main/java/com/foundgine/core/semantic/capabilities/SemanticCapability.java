package com.foundgine.core.semantic.capabilities;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.foundgine.core.abstractions.AuthorizationDecision;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.SemanticVersionSet;
import com.foundgine.core.semantic.security.SemanticCapabilitySecurityDefaults;

import java.util.List;

/** <p>A named capability exposed by the semantic model. */
public record SemanticCapability(
        String id,
        String name,
        EntityId targetEntityId,
        AuthorizationDecision access,
        List<SemanticCapabilityInput> inputs,
        List<SemanticCapabilityConstraint> constraints,
        List<SemanticCapabilityEffect> effects,
        List<String> fields,
        List<String> relationships,
        String operation,
        boolean hasSideEffects,
        boolean isIdempotent,
        int version,
        List<String> requiredSecurityInvariants) {

    public static SemanticCapability ofDefaults(
            String id,
            String name,
            EntityId targetEntityId,
            AuthorizationDecision access,
            List<SemanticCapabilityInput> inputs,
            List<SemanticCapabilityConstraint> constraints,
            List<SemanticCapabilityEffect> effects,
            List<String> fields,
            List<String> relationships) {
        return new SemanticCapability(
                id,
                name,
                targetEntityId,
                access,
                inputs,
                constraints,
                effects,
                fields,
                relationships,
                "read",
                false,
                false,
                SemanticVersionSet.CURRENT_CAPABILITY_VERSION,
                List.of());
    }

    /**
     * <p>Returns the canonical invariant set when callers did not explicitly supply one.
     *
     * <p> Without the annotation this value is silently absent from the serialized contract.
     */
    @JsonProperty("effectiveSecurityInvariants")
    public List<String> effectiveSecurityInvariants() {
        return !requiredSecurityInvariants.isEmpty()
                ? requiredSecurityInvariants
                : SemanticCapabilitySecurityDefaults.forCapability(this);
    }
}
