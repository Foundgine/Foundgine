package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Runs the shared platform corpus ({@code src/conformance/configuration/platform}) against the Java compiler. The
 * same manifest drives the Python reference: schema-invalid fixtures must be rejected, semantically invalid ones must
 * be rejected with the bracketed reason code, and the valid one must compile to the shared canonical fingerprint.
 */
class FoundgineYamlPlatformConformanceTest {
    private static final String ROOT = "platform/";

    @Test
    void platformCorpusMatchesTheSharedManifest() throws IOException {
        JsonNode manifest = new ObjectMapper().readTree(read(ROOT + "fixture-manifest.json"));
        int checked = 0;
        for (JsonNode fixture : manifest.path("fixtures")) {
            String path = fixture.path("path").asText();
            String yaml = read(ROOT + path);
            boolean schemaValid = "valid".equals(fixture.path("schema").asText());
            boolean semanticValid = "valid".equals(fixture.path("semantic").asText());
            if (schemaValid && semanticValid) {
                FoundgineYamlCompilation compilation = assertDoesNotThrow(() -> FoundgineYamlConfigurationCompiler.compile(yaml), path);
                if (fixture.has("canonicalFingerprint"))
                    assertEquals(fixture.path("canonicalFingerprint").asText(), compilation.fingerprint(), path);
            } else {
                FoundgineYamlConfigurationException failure = assertThrows(
                        FoundgineYamlConfigurationException.class, () -> FoundgineYamlConfigurationCompiler.compile(yaml), path);
                if (schemaValid && fixture.has("reason")) {
                    String code = "[" + fixture.path("reason").asText() + "] ";
                    assertTrue(failure.errors().stream().anyMatch(error -> error.startsWith(code)),
                            path + " expected " + code + "but got " + failure.errors());
                }
            }
            checked++;
        }
        assertEquals(manifest.path("fixtures").size(), checked);
        assertTrue(checked >= 25, "platform corpus is unexpectedly small: " + checked);
    }

    private static String read(String name) throws IOException {
        try (InputStream stream = FoundgineYamlPlatformConformanceTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(stream, "Missing shared configuration fixture " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
