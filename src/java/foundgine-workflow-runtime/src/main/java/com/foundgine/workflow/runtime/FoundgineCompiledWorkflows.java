package com.foundgine.workflow.runtime;

import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.FoundgineServiceRegistry;
import com.foundgine.runtime.IFoundgineExecutor;
import com.foundgine.runtime.semantics.IFoundgineModelCatalog;
import com.foundgine.runtime.semantics.IFoundgineVersionedRuntimeCatalog;
import com.foundgine.workflow.CompiledSemanticWorkflow;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;

/**
 * Java parity for C# {@code AddFoundgineCompiledWorkflows} and {@code CompiledSemanticWorkflowExecutor}: registers the
 * compiled YAML workflow catalogue and binds its operation port to the Foundgine runtime registered by
 * {@code addFoundgine}.
 *
 * <p>Requires a registered {@link CompiledSemanticWorkflow.Authorizer} and
 * {@link FoundgineSemanticWorkflowOperationExecutor.SecurityContextResolver} (host identity state; never caller input).
 * Hosts with a model catalogue and a versioned runtime catalogue use the versioned resolver; single-model hosts must
 * pass {@code singleModelLabel} unless their model already carries a release label. A registered {@link Executor} runs
 * the steps of a wave in parallel; the common pool is used when none is registered.
 */
public final class FoundgineCompiledWorkflows {
    private final CompiledSemanticWorkflow.Catalog catalog;
    private final CompiledSemanticWorkflow.Authorizer authorizer;
    private final CompiledSemanticWorkflow.OperationExecutor operations;
    private final Executor parallelExecutor;

    public FoundgineCompiledWorkflows(CompiledSemanticWorkflow.Catalog catalog, CompiledSemanticWorkflow.Authorizer authorizer,
                                      CompiledSemanticWorkflow.OperationExecutor operations, Executor parallelExecutor) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.parallelExecutor = Objects.requireNonNull(parallelExecutor, "parallelExecutor");
    }

    public CompiledSemanticWorkflow.Catalog catalog() { return catalog; }

    /** Runs a compiled workflow; every step is authorized and then executed through the Foundgine runtime. */
    public CompiledSemanticWorkflow.Result execute(String workflow, String securityContextReference,
                                                   CompiledSemanticWorkflow.EvidenceReference inputReference,
                                                   Map<String, Object> inputEvidence) {
        return CompiledSemanticWorkflow.execute(catalog, workflow, securityContextReference, inputReference, inputEvidence,
                authorizer, operations, parallelExecutor);
    }

    /** Registers the catalogue, the engine resolver, the Foundgine-bound operation port and the workflow runner. */
    public static FoundgineServiceRegistry addFoundgineCompiledWorkflows(
            FoundgineServiceRegistry services, CompiledSemanticWorkflow.Catalog catalog,
            Collection<FoundgineSemanticWorkflowOperationExecutor.IntegrationBinding> bindings,
            SemanticModel singleModel, String singleModelLabel) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(catalog, "catalog");
        var frozenBindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
        services.addSingletonInstance(CompiledSemanticWorkflow.Catalog.class, catalog);
        services.addSingleton(FoundgineSemanticWorkflowOperationExecutor.EngineResolver.class, () -> {
            var runtimes = services.getService(IFoundgineVersionedRuntimeCatalog.class);
            var models = services.getService(IFoundgineModelCatalog.class);
            if (runtimes.isPresent() && models.isPresent())
                return FoundgineWorkflowEngineResolvers.versioned(runtimes.get(), models.get());
            if (singleModel == null)
                throw new IllegalStateException("No Foundgine model catalogue is registered; pass the single semantic model this worker serves.");
            return FoundgineWorkflowEngineResolvers.singleModel(
                    services.getRequiredService(IFoundgineExecutor.class), singleModel, singleModelLabel);
        });
        services.addSingleton(CompiledSemanticWorkflow.OperationExecutor.class, () -> new FoundgineSemanticWorkflowOperationExecutor(
                frozenBindings,
                services.getRequiredService(FoundgineSemanticWorkflowOperationExecutor.EngineResolver.class),
                services.getRequiredService(FoundgineSemanticWorkflowOperationExecutor.SecurityContextResolver.class)));
        services.addSingleton(FoundgineCompiledWorkflows.class, () -> new FoundgineCompiledWorkflows(
                services.getRequiredService(CompiledSemanticWorkflow.Catalog.class),
                services.getRequiredService(CompiledSemanticWorkflow.Authorizer.class),
                services.getRequiredService(CompiledSemanticWorkflow.OperationExecutor.class),
                services.getService(Executor.class).orElseGet(ForkJoinPool::commonPool)));
        return services;
    }
}
