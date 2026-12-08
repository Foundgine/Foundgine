package com.foundgine.runtime.configuration;

import java.util.Objects;

/** Credential material resolved by the host for one adapter call. Never serialized, cached or logged by Foundgine. */
public final class FoundgineYamlResolvedCredential {
    private final String type;
    private final String secret;

    public FoundgineYamlResolvedCredential(String type, String secret) {
        this.type = Objects.requireNonNull(type, "type");
        this.secret = Objects.requireNonNull(secret, "secret");
    }

    public String type() { return type; }
    public String secret() { return secret; }

    @Override
    public String toString() { return type + " credential (redacted)"; }
}
