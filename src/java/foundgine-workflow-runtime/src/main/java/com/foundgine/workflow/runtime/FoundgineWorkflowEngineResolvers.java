package com.foundgine.workflow.runtime;

import com.foundgine.core.semantic.ModelVersionLabel;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.IFoundgineExecutor;
import com.foundgine.runtime.semantics.IFoundgineModelCatalog;
import com.foundgine.runtime.semantics.IFoundgineVersionedRuntimeCatalog;
import com.foundgine.workflow.StitchingException;
import com.foundgine.workflow.runtime.FoundgineSemanticWorkflowOperationExecutor.EngineLease;
import com.foundgine.workflow.runtime.FoundgineSemanticWorkflowOperationExecutor.EngineResolver;

import java.util.Objects;

/** Java implementation of the C# {@code FoundgineVersionedWorkflowEngineResolver} / {@code FoundgineSingleModelWorkflowEngineResolver}. */
public final class FoundgineWorkflowEngineResolvers {
    private FoundgineWorkflowEngineResolvers() {}

    /**
     * Multi-release host: resolves the step's {@code @label} through the versioned runtime catalogue. Each step holds
     * an execution lease, so a release being retired drains in-flight workflow steps, and retiring or retired
     * releases fail closed.
     */
    public static EngineResolver versioned(IFoundgineVersionedRuntimeCatalog runtimes, IFoundgineModelCatalog models) {
        Objects.requireNonNull(runtimes, "runtimes");
        Objects.requireNonNull(models, "models");
        return label -> {
            var registration = models.get(label);
            var lease = runtimes.acquire(registration.label());
            try {
                return new EngineLease(lease.engine(), registration.model(), lease::close);
            } catch (RuntimeException failure) {
                lease.close();
                throw failure;
            }
        };
    }

    /**
     * Single-release host: one engine and its model. The step's {@code @label} must equal the model's release label (or
     * the explicitly configured label when the model carries none), so a v2 step can never run against a v1 model.
     */
    public static EngineResolver singleModel(IFoundgineExecutor executor, SemanticModel model, String label) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(model, "model");
        var frozen = model.freeze();
        var modelLabel = frozen.versionLabel().orElse(null);
        if (modelLabel == null && label == null)
            throw new IllegalArgumentException("The semantic model has no release label; pass the label it serves.");
        if (label != null && modelLabel != null && !ModelVersionLabel.normalize(label).equalsIgnoreCase(modelLabel))
            throw new IllegalArgumentException("Label '" + label + "' does not match the model's release label '" + modelLabel + "'.");
        var served = ModelVersionLabel.normalize(modelLabel != null ? modelLabel : label);
        return requested -> {
            var normalized = ModelVersionLabel.tryNormalize(requested);
            if (normalized == null || !normalized.equalsIgnoreCase(served))
                throw new StitchingException("This worker serves semantic model '" + served + "', not '" + requested + "'.");
            return new EngineLease(executor, frozen, null);
        };
    }
}
