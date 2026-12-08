package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata;

/** Host-owned credential lookup. The YAML only carries a reference; this resolves it at call time. */
@FunctionalInterface
public interface IFoundgineYamlCredentialProvider {
    /** Returns the credential for an authentication declaration, or null when the host cannot resolve it. */
    FoundgineYamlResolvedCredential resolve(AuthenticationMetadata authentication);
}
