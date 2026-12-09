package com.enterprise.erp.foundgine;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlSemanticModelCompiler;

/** Loads the ERP semantic contract and PostgreSQL source declarations from YAML. */
record ErpYamlContract(SemanticModel semanticModel, IntegrationMetadata integrationMetadata) {}

final class ErpYamlConfiguration {
    private ErpYamlConfiguration() {}

    static ErpYamlContract compile() {
        // Root file plus its include list (assets, models, integrations), resolved relative to /foundgine/ on the classpath.
        var compilation = FoundgineYamlConfigurationCompiler.compileResource(ErpYamlConfiguration.class, "/foundgine/erp.yaml");
        var integration = FoundgineYamlIntegrationCompiler.compileMetadata(compilation, null);
        var semantic = FoundgineYamlSemanticModelCompiler.compile(compilation, null);
        return new ErpYamlContract(semantic, integration);
    }
}
