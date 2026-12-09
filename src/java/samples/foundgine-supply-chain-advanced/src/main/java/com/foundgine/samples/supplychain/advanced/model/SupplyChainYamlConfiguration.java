package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlSemanticModelCompiler;
import java.util.Map;

/** Loads the YAML-owned Advanced Supply Chain aliases, relationships and DB source inventory. */
record SupplyChainYamlContract(SemanticModel semanticModel, IntegrationMetadata integrationMetadata) {}

final class SupplyChainYamlConfiguration {
    private SupplyChainYamlConfiguration() {}

    static SupplyChainYamlContract compile(int productVersion) {
        if (productVersion != 1 && productVersion != 2)
            throw new IllegalArgumentException("Supported Product contract versions are 1 and 2, got " + productVersion + ".");
        var compilation = FoundgineYamlConfigurationCompiler.compileResource(
                SupplyChainYamlConfiguration.class, "/foundgine/supply-chain.yaml");
        var selectedVersions = Map.of("Product", "v" + productVersion);
        var integration = FoundgineYamlIntegrationCompiler.compileMetadata(compilation, selectedVersions);
        var semantic = FoundgineYamlSemanticModelCompiler.compile(compilation, selectedVersions);
        return new SupplyChainYamlContract(semantic, integration);
    }
}
