package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The Java canonical IR must match the shared golden files byte for byte. */
class FoundgineCanonicalIrTest {
    @Test
    void matchesTheSharedGoldenFiles() throws IOException {
        Path corpus = corpus();
        JsonNode cases = new ObjectMapper().readTree(corpus.resolve("ir/cases.json").toFile()).path("cases");
        int checked = 0;
        for (JsonNode item : cases) {
            String name = item.path("name").asText();
            Path source = corpus.resolve(item.path("source").asText()).normalize();
            String actual = FoundgineCanonicalIr.compile(FoundgineYamlConfigurationCompiler.compileFile(source)) + "\n";
            String golden = Files.readString(corpus.resolve("ir/" + name + ".ir.json"), StandardCharsets.UTF_8);
            assertEquals(golden.replace("\r\n", "\n"), actual, name);
            checked++;
        }
        assertEquals(cases.size(), checked);
    }

    @Test
    void schemaVersionThreeIsRejected() {
        Path fixture = corpus().resolve("invalid/unsupported-schema-version.yaml");
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compileFile(fixture));
    }

    private static Path corpus() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("src/conformance/configuration");
            if (Files.isRegularFile(candidate.resolve("ir/cases.json"))) return candidate;
        }
        throw new IllegalStateException("src/conformance/configuration was not found above the working directory.");
    }
}
