package com.foundgine.runtime.authorization;

/**
 * Result of checking a claim value against the formats declared by the authorization model.
 * For a scope claim, value is a typed array (int[], long[], UUID[] or String[]); otherwise it is the original text.
 */
public record ClaimCheck(boolean valid, String reason, Object value) {
    static ClaimCheck invalid(String reason) { return new ClaimCheck(false, reason, null); }
}
