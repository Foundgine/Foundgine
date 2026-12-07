package com.foundgine.core.serialization;

/**
 * Bounds applied while parsing untrusted structured intent. These limits are intentionally enforced
 * at the protocol boundary before semantic resolution.
 */
public record JsonReadIntentAdapterOptions(
        int maxSelectionDepth,
        int maxSelections,
        int maxFilterDepth,
        int maxFilterNodes,
        int maxJsonValueDepth,
        boolean rejectUnknownProperties) {

    public JsonReadIntentAdapterOptions() {
        this(32, 256, 32, 256, 16, true);
    }
}
