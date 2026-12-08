package com.foundgine.runtime.configuration;

import java.util.List;

/** Raised when YAML cannot be parsed or violates the Foundgine configuration v1 contract. */
public final class FoundgineYamlConfigurationException extends IllegalArgumentException {
    private final List<String> errors;

    public FoundgineYamlConfigurationException(List<String> errors) {
        super("Foundgine YAML configuration is invalid:\n - " + String.join("\n - ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() { return errors; }
}
