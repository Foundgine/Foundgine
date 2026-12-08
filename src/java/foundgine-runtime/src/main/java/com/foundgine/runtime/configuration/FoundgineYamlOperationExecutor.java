package com.foundgine.runtime.configuration;

import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * Dispatches normalized YAML operations only after the host's Foundgine authorization adapter approves them.
 * This is an integration dispatch bridge, not a replacement for semantic planning or ExecutionIR execution.
 */
public final class FoundgineYamlOperationExecutor {
    private final MetadataRegistry metadata;
    private final FoundgineYamlOperationAuthorizer authorizer;
    private final Map<String, java.util.function.Supplier<FoundgineYamlOperationHandler>> handlers;

    public FoundgineYamlOperationExecutor(MetadataRegistry metadata, FoundgineYamlOperationAuthorizer authorizer,
            Map<String, java.util.function.Supplier<FoundgineYamlOperationHandler>> handlers) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
        this.handlers = Map.copyOf(Objects.requireNonNull(handlers, "handlers"));
    }

    public CompletionStage<ExecutionResult> execute(FoundgineYamlOperationRequest request) {
        Objects.requireNonNull(request, "request");
        IntegrationMetadata integration = metadata.getIntegrationMetadata(request.domainName(), request.domainVersion());
        IntegrationMetadata.IntegrationOperationMetadata operation = integration.operations().stream()
                .filter(x -> x.modelName().equals(request.modelName())
                        && x.modelVersion().equals(request.modelVersion())
                        && x.id().equals(request.operationId()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("YAML operation is not registered: "
                        + request.modelName() + "/" + request.modelVersion() + "/" + request.operationId()));

        // Handler lookup and side effects happen only after authorization succeeds.
        return authorizer.authorize(operation, request.caller()).thenCompose(allowed -> {
            if (!Boolean.TRUE.equals(allowed))
                throw new SecurityException("YAML operation '" + operation.id() + "' was denied by the Foundgine authorization adapter.");
            java.util.function.Supplier<FoundgineYamlOperationHandler> resolver = handlers.get(operation.id());
            if (resolver == null) throw new IllegalStateException("No host-owned execution handler is registered for YAML operation '" + operation.id() + "'.");
            FoundgineYamlOperationHandler handler = Objects.requireNonNull(resolver.get(), "Host handler resolver returned null.");
            return handler.execute(request, integration, operation).thenApply(result ->
                    Objects.requireNonNull(result, "Execution handler returned null."));
        });
    }
}
