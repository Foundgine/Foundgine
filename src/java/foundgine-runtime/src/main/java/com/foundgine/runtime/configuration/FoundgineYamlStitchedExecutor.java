package com.foundgine.runtime.configuration;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.execution.ExecutionRow;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.ModelContractMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.RelationshipMetadata;
import com.foundgine.runtime.IFoundgineExecutor;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Runs a parent segment and a child segment through their own {@link IFoundgineExecutor}s and stitches the projected
 * rows along one declared relationship. Each segment is a complete, independently authorized engine execution: the
 * child request must carry its own security context and warrant, and a warrant is never shared between segments
 * because the engine consumes it once. This class never reads data itself and never widens access; it only combines
 * rows the engines already returned.
 */
public final class FoundgineYamlStitchedExecutor {
    private final IntegrationMetadata integration;
    private final FoundgineYamlMappingProjector projector;
    private final IFoundgineExecutor parentExecutor;
    private final IFoundgineExecutor childExecutor;
    private final int maxJoinKeys;
    public static final int DEFAULT_MAX_JOIN_KEYS = 10_000;

    public FoundgineYamlStitchedExecutor(IntegrationMetadata integration, FoundgineYamlMappingProjector projector,
            IFoundgineExecutor parentExecutor, IFoundgineExecutor childExecutor) {
        this(integration, projector, parentExecutor, childExecutor, DEFAULT_MAX_JOIN_KEYS);
    }

    public FoundgineYamlStitchedExecutor(IntegrationMetadata integration, FoundgineYamlMappingProjector projector,
            IFoundgineExecutor parentExecutor, IFoundgineExecutor childExecutor, int maxJoinKeys) {
        this.integration = Objects.requireNonNull(integration, "integration");
        this.projector = Objects.requireNonNull(projector, "projector");
        this.parentExecutor = Objects.requireNonNull(parentExecutor, "parentExecutor");
        this.childExecutor = Objects.requireNonNull(childExecutor, "childExecutor");
        if (maxJoinKeys <= 0) throw new IllegalArgumentException("The join-key limit must be positive.");
        this.maxJoinKeys = maxJoinKeys;
    }

    /**
     * @param childRequestFactory builds the child segment request from the distinct, non-null parent join keys; it is
     *     not called when the parent returned no join keys
     */
    public CompletionStage<List<Map<String, Object>>> executeAsync(String parentModel, String parentVersion,
            String relationshipName, SemanticRequest parentRequest,
            Function<Set<Object>, SemanticRequest> childRequestFactory, ExecutionContext context,
            CancellationToken cancellationToken) {
        Objects.requireNonNull(parentRequest, "parentRequest");
        Objects.requireNonNull(childRequestFactory, "childRequestFactory");
        CancellationToken token = cancellationToken == null ? CancellationToken.NONE : cancellationToken;
        if (parentRequest.security() == null)
            throw new SecurityException("The parent segment requires its own security context.");

        ModelContractMetadata parent = model(parentModel, parentVersion);
        RelationshipMetadata relationship = parent.relationships().stream()
                .filter(x -> x.name().equals(relationshipName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Model '" + parentModel
                        + "' declares no relationship '" + relationshipName + "'."));
        ModelContractMetadata child = onlyVersionOf(relationship.target());

        return parentExecutor.executeAsync(parentRequest, context, token).thenCompose(parentResult -> {
            List<Map<String, Object>> parents = project(parentResult, parent);
            Set<Object> keys = new LinkedHashSet<>();
            for (Map<String, Object> row : parents) {
                Object key = row.get(relationship.sourceProperty());
                if (key != null && keys.add(key) && keys.size() > maxJoinKeys)
                    throw new IllegalStateException("Relationship '" + relationship.name()
                            + "' exceeded the configured join-key limit of " + maxJoinKeys + ".");
            }
            if (keys.isEmpty())
                return java.util.concurrent.CompletableFuture.completedFuture(
                        FoundgineYamlRelationshipStitcher.stitch(parents, List.of(), relationship));

            SemanticRequest childRequest = Objects.requireNonNull(childRequestFactory.apply(Set.copyOf(keys)),
                    "childRequestFactory returned null.");
            if (childRequest.security() == null)
                throw new SecurityException("The child segment requires its own security context.");
            var parentWarrant = parentRequest.security().warrant();
            var childWarrant = childRequest.security().warrant();
            if (Objects.equals(childWarrant.id(), parentWarrant.id())
                    || Objects.equals(childWarrant.digest(), parentWarrant.digest()))
                throw new SecurityException("The child segment must have a distinct warrant identity.");

            return childExecutor.executeAsync(childRequest, context, token).thenApply(childResult ->
                    FoundgineYamlRelationshipStitcher.stitch(parents, project(childResult, child), relationship));
        });
    }

    private List<Map<String, Object>> project(ExecutionResult result, ModelContractMetadata model) {
        Objects.requireNonNull(result, "A segment returned no result.");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ExecutionRow row : result.rows())
            rows.add(projector.projectResponse(model.name(), model.version(), row.values()));
        return rows;
    }

    private ModelContractMetadata model(String name, String version) {
        return integration.models().stream().filter(x -> x.name().equals(name) && x.version().equals(version))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Model '" + name + "' version '" + version + "' is not part of this integration."));
    }

    /** A relationship names only a model, so an ambiguous target version fails closed instead of picking one. */
    private ModelContractMetadata onlyVersionOf(String name) {
        List<ModelContractMetadata> matches = integration.models().stream().filter(x -> x.name().equals(name)).toList();
        if (matches.size() != 1)
            throw new IllegalStateException("Relationship target '" + name + "' must resolve to exactly one model version, found "
                    + matches.size() + ".");
        return matches.get(0);
    }
}
