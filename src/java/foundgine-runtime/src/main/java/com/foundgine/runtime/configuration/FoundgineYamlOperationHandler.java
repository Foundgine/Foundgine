package com.foundgine.runtime.configuration;

import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import java.util.concurrent.CompletionStage;

/** Host-owned implementation for one YAML operation (HTTP adapter or custom service). */
@FunctionalInterface
public interface FoundgineYamlOperationHandler {
    CompletionStage<ExecutionResult> execute(FoundgineYamlOperationRequest request, IntegrationMetadata integration,
            IntegrationMetadata.IntegrationOperationMetadata operation);
}
