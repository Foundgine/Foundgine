package com.foundgine.runtime.configuration;

/** Raised when a source value cannot be converted to its declared semantic type. Messages never echo the value. */
public final class FoundgineYamlConversionException extends IllegalArgumentException {
    private final String path;
    private final String type;

    public FoundgineYamlConversionException(String path, String type, String reason) {
        super("Cannot convert '" + path + "' to " + type + ": " + reason + ".");
        this.path = path;
        this.type = type;
    }

    public String path() { return path; }
    public String type() { return type; }
}
