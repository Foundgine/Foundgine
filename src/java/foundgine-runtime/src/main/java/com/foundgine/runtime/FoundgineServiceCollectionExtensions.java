package com.foundgine.runtime;

import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.SemanticContractSnapshot;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.authorization.AllowAllSemanticAuthorizationPolicy;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.core.semantic.security.SecurityInvariantContractValidator;
import com.foundgine.runtime.controlplane.auditlog.IAuditLog;
import com.foundgine.runtime.semantics.FoundgineModelCatalog;
import com.foundgine.runtime.semantics.IFoundgineModelCatalog;
import java.util.Map;

import java.util.Objects;

/**
 * Framework-neutral Java implementation for the corresponding Foundgine {@code AddFoundgine} extension methods.
 *
 * <p>The C# API targets {@code IServiceCollection}. Java deliberately does not introduce a
 * dependency on one particular DI framework. This adapter performs the same startup trust-boundary
 * work and registers the resulting objects in {@link FoundgineServiceRegistry}. Applications can
 * then bridge that registry into their DI container.
 */
public final class FoundgineServiceCollectionExtensions {
    private FoundgineServiceCollectionExtensions() {}

    /** Java parity for C# AddFoundgineModelCatalog: registers immutable named models and an explicit default. */
    public static FoundgineServiceRegistry addFoundgineModelCatalog(
            FoundgineServiceRegistry services, Map<String, SemanticModel> models, String defaultLabel) {
        Objects.requireNonNull(services, "services");
        services.addSingletonInstance(IFoundgineModelCatalog.class, new FoundgineModelCatalog(models, defaultLabel));
        return services;
    }

    public static FoundgineServiceRegistry addFoundgine(
            FoundgineServiceRegistry services,
            SemanticModel model,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider) {
        return addFoundgine(
                services, model, new AllowAllSemanticAuthorizationPolicy(), compiler, provider);
    }

    public static FoundgineServiceRegistry addFoundgine(
            FoundgineServiceRegistry services,
            SemanticModel model,
            ISemanticAuthorizationPolicy authorizationPolicy,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(authorizationPolicy, "authorizationPolicy");
        Objects.requireNonNull(compiler, "compiler");
        Objects.requireNonNull(provider, "provider");

        FoundgineOptions options =
                new FoundgineOptions().model(model).authorizationPolicy(authorizationPolicy);

        SemanticContractSnapshot contract = model.freeze().createSnapshot();
        SecurityInvariantContractValidator.ensureContractValid(
                com.foundgine.runtime.capabilities.SemanticCapabilityContractDiscovery
                        .describe(model, authorizationPolicy));

        services.addSingletonInstance(FoundgineOptions.class, options);
        services.addSingletonInstance(IAuditLog.class, options.auditLog());
        services.addSingletonInstance(SemanticContractSnapshot.class, contract);
        services.addSingleton(
                FoundgineEngine.class,
                () -> new FoundgineEngine(options, contract, compiler, provider));
        services.addSingleton(
                IFoundgine.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(
                IFoundgineExecutor.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(IFoundgineResultHandles.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(IFoundgineExportExecutor.class, () -> services.getRequiredService(FoundgineEngine.class));

        if (options.mutationSchema() != null && options.mutationProvider() != null) {
            services.addSingleton(
                    IFoundgineMutations.class,
                    () ->
                            new FoundgineMutationEngine(
                                    options.mutationSchema(),
                                    options.authorizationPolicy(),
                                    options.mutationProvider(),
                                    options.model(),
                                    options.warrantKeyResolver(),
                                    options.expectedWarrantIssuer(),
                                    options.warrantReplayStore(),
                                    options.securityResourceLimits(),
                                    options.warrantRevocationStore(),
                                    options.warrantDelegationTrustResolver(),
                                    options.auditLog(),
                                    options.mutationLedger(),
                                    options.mutationReconciler(),
                                    options.mutationLease(), options.mutationRecoveryLease()).resultCacheInvalidator(options.resultCache()).requireApproval(options.requireMutationApproval()));
        }
        return services;
    }

    public static FoundgineServiceRegistry addFoundgine(
            FoundgineServiceRegistry services,
            FoundgineOptions options,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider) {
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(compiler, "compiler");
        Objects.requireNonNull(provider, "provider");

        FoundgineModelCatalog modelCatalog = options.buildModelCatalog();
        if (modelCatalog != null) {
            if (options.model() == null) options.model(modelCatalog.getDefault().model());
            if (options.authorizationPolicy() == null
                    && modelCatalog.getDefault().authorizationPolicy() != null)
                options.authorizationPolicy(modelCatalog.getDefault().authorizationPolicy());
            services.addSingletonInstance(IFoundgineModelCatalog.class, modelCatalog);
        }
        if (options.authorizationPolicy() == null) {
            if (options.authorizationConfiguration() != null)
                options.authorizationPolicy(
                        new com.foundgine.runtime.authorization.ConfiguredSemanticAuthorizationPolicy(
                                options.authorizationConfiguration(),
                                options.authorizationContext()));
            else
                throw new IllegalStateException(
                        "Foundgine requires an ISemanticAuthorizationPolicy or configured"
                                + " authorization for the default model.");
        }
        if (options.model() == null)
            throw new IllegalStateException("Foundgine requires FoundgineOptions.model() or at least one named model.");
        SemanticContractSnapshot contract = options.model().freeze().createSnapshot();
        services.addSingletonInstance(FoundgineOptions.class, options);
        services.addSingletonInstance(IAuditLog.class, options.auditLog());
        services.addSingletonInstance(SemanticContractSnapshot.class, contract);
        services.addSingleton(
                FoundgineEngine.class,
                () -> new FoundgineEngine(options, contract, compiler, provider));
        if (modelCatalog != null) {
            services.addSingleton(
                    com.foundgine.runtime.semantics.IFoundgineVersionedRuntimeCatalog.class,
                    () -> new com.foundgine.runtime.semantics.FoundgineVersionedRuntimeCatalog(
                            modelCatalog,
                            registration -> {
                                SemanticContractSnapshot selectedContract =
                                        registration.model().freeze().createSnapshot();
                                return new FoundgineEngine(
                                        options, selectedContract, compiler, provider, registration.model(), registration.authorizationPolicy() != null ? registration.authorizationPolicy() : options.authorizationPolicy());
                            }));
        }
        if (modelCatalog != null && modelCatalog.labels().stream().anyMatch(label -> {
                var registration = modelCatalog.get(label);
                return registration.mutationSchema() != null || registration.mutationProvider() != null;
            })) {
            services.addSingleton(
                    com.foundgine.runtime.semantics.IFoundgineVersionedMutationCatalog.class,
                    () -> new com.foundgine.runtime.semantics.FoundgineVersionedMutationCatalog(
                            modelCatalog,
                            services.getRequiredService(com.foundgine.runtime.semantics.IFoundgineVersionedRuntimeCatalog.class),
                            registration -> {
                                ISemanticAuthorizationPolicy versionPolicy = registration.authorizationPolicy();
                                if (versionPolicy == null)
                                    throw new IllegalStateException("Semantic model '" + registration.label()
                                            + "' must define its own authorization policy before mutations can be enabled.");
                                return new FoundgineMutationEngine(
                                        registration.mutationSchema(), versionPolicy, registration.mutationProvider(),
                                        registration.model(), options.warrantKeyResolver(), options.expectedWarrantIssuer(),
                                        options.warrantReplayStore(), options.securityResourceLimits(),
                                        options.warrantRevocationStore(), options.warrantDelegationTrustResolver(),
                                        options.auditLog(), options.mutationLedger(), options.mutationReconciler(),
                                        options.mutationLease(), options.mutationRecoveryLease()).resultCacheInvalidator(options.resultCache()).requireApproval(options.requireMutationApproval());
                            }));
        }

        services.addSingleton(
                IFoundgine.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(
                IFoundgineExecutor.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(IFoundgineResultHandles.class, () -> services.getRequiredService(FoundgineEngine.class));
        services.addSingleton(IFoundgineExportExecutor.class, () -> services.getRequiredService(FoundgineEngine.class));
        boolean hasVersionScopedMutations = modelCatalog != null && modelCatalog.labels().stream().anyMatch(label -> {
            var registration = modelCatalog.get(label);
            return registration.mutationSchema() != null || registration.mutationProvider() != null;
        });
        if (!hasVersionScopedMutations && options.mutationSchema() != null && options.mutationProvider() != null) {
            services.addSingleton(
                    IFoundgineMutations.class,
                    () ->
                            new FoundgineMutationEngine(
                                    options.mutationSchema(),
                                    options.authorizationPolicy(),
                                    options.mutationProvider(),
                                    options.model(),
                                    options.warrantKeyResolver(),
                                    options.expectedWarrantIssuer(),
                                    options.warrantReplayStore(),
                                    options.securityResourceLimits(),
                                    options.warrantRevocationStore(),
                                    options.warrantDelegationTrustResolver(),
                                    options.auditLog(),
                                    options.mutationLedger(),
                                    options.mutationReconciler(),
                                    options.mutationLease(), options.mutationRecoveryLease()).resultCacheInvalidator(options.resultCache()).requireApproval(options.requireMutationApproval()));
        }
        options.applyCapabilities(services);
        return services;
    }
}
