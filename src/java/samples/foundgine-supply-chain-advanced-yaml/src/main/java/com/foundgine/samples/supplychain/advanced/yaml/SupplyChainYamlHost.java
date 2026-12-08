package com.foundgine.samples.supplychain.advanced.yaml;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.runtime.configuration.FoundgineYamlActivationPlan;
import com.foundgine.runtime.configuration.FoundgineYamlCompilation;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationPlan;
import com.foundgine.runtime.configuration.FoundgineYamlSemanticModelCompiler;
import com.foundgine.runtime.semantics.FoundgineModelCatalog;
import java.util.Map;

/**
 * The whole host of the YAML sample. It holds no semantic configuration: it loads the YAML contract, asks the
 * existing Foundgine compilers to materialize it, and registers the results in the ordinary MetadataRegistry.
 */
public final class SupplyChainYamlHost {
    private static final String RESOURCE = "/foundgine/supply-chain-yaml.yaml";

    private SupplyChainYamlHost() {}

    /** Everything the YAML contract compiles to, for one selected Product contract version. */
    public record Contract(
            FoundgineYamlCompilation compilation,
            FoundgineYamlActivationPlan activation,
            FoundgineYamlIntegrationPlan integration,
            SemanticModel semanticModel,
            IntegrationMetadata integrationMetadata) {}

    /** Parses, validates and fingerprints the YAML contract. */
    public static FoundgineYamlCompilation load() {
        return FoundgineYamlConfigurationCompiler.compileResource(SupplyChainYamlHost.class, RESOURCE);
    }

    /** Compiles the contract with the given Product version (1 or 2). Selection is explicit; there is no fallback. */
    public static Contract compile(int productVersion) {
        var selected = select(productVersion);
        var compilation = load();
        return new Contract(
                compilation,
                FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, selected),
                FoundgineYamlIntegrationCompiler.compile(compilation, selected),
                FoundgineYamlSemanticModelCompiler.compile(compilation, selected),
                FoundgineYamlIntegrationCompiler.compileMetadata(compilation, selected));
    }

    /** A MetadataRegistry carrying the YAML semantic overlay and integration metadata. */
    public static MetadataRegistry buildRegistry(int productVersion) {
        var selected = select(productVersion);
        var compilation = load();
        var registry = new MetadataRegistry();
        FoundgineYamlSemanticModelCompiler.registerSemanticOverlay(compilation, registry, selected);
        FoundgineYamlIntegrationCompiler.registerMetadata(compilation, registry, selected);
        return registry;
    }

    /** The one-release model catalog labelled with the YAML domain version. */
    public static FoundgineModelCatalog createCatalog(int productVersion) {
        return FoundgineYamlSemanticModelCompiler.createModelCatalog(load(), select(productVersion));
    }

    private static Map<String, String> select(int productVersion) {
        if (productVersion != 1 && productVersion != 2)
            throw new IllegalArgumentException("Supported Product contract versions are 1 and 2, got " + productVersion + ".");
        return Map.of("Product", "v" + productVersion);
    }
}
