package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;

/** Parsed and semantically validated YAML v1 configuration with canonical JSON and fingerprint. */
public record FoundgineYamlCompilation(JsonNode document, String canonicalJson, String fingerprint) {}
