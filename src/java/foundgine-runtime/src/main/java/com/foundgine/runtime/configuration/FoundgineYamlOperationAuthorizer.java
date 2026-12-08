package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import java.util.concurrent.CompletionStage;

/** Authorization adapter which must delegate to the application's existing Foundgine authorization path. */
@FunctionalInterface
public interface FoundgineYamlOperationAuthorizer {
    CompletionStage<Boolean> authorize(IntegrationMetadata.IntegrationOperationMetadata operation,
            SecurityExecutionContext caller);
}
