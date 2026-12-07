package com.foundgine.core.semantic.capabilities;

/** <p>Describes one input accepted by a semantic capability. */
public record SemanticCapabilityInput(
        String name, String type, boolean required, String description) {

    public SemanticCapabilityInput(String name, String type, boolean required) {
        this(name, type, required, null);
    }
}
