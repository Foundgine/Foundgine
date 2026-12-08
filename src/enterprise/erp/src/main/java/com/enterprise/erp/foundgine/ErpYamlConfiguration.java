package com.enterprise.erp.foundgine;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlSemanticModelCompiler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Loads the ERP semantic contract and PostgreSQL source declarations from YAML. */
record ErpYamlContract(SemanticModel semanticModel, IntegrationMetadata integrationMetadata) {}

final class ErpYamlConfiguration {
    private ErpYamlConfiguration() {}

    static ErpYamlContract compile() {
        try (InputStream input = ErpYamlConfiguration.class.getResourceAsStream("/foundgine/erp.yaml")) {
            if (input == null) throw new IllegalStateException("Missing /foundgine/erp.yaml resource.");
            String yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            var compilation = FoundgineYamlConfigurationCompiler.compile(yaml);
            var integration = FoundgineYamlIntegrationCompiler.compileMetadata(compilation, null);
            var semantic = FoundgineYamlSemanticModelCompiler.compile(compilation, null);
            return new ErpYamlContract(semantic, integration);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read ERP YAML configuration.", exception);
        }
    }
}
