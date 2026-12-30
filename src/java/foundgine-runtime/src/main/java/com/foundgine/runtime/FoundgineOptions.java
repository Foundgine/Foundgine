package com.foundgine.runtime;


import com.foundgine.core.abstractions.MutationSchema;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.semantics.FoundgineModelCatalog;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.core.semantic.metadata.IMetadataCatalog;
import com.foundgine.core.semantic.security.execution.SecurityResourceLimits;
import com.foundgine.core.semantic.security.warrants.*;
import com.foundgine.core.semantic.security.warrants.ISecurityWarrantReplayStore;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import com.foundgine.runtime.controlplane.auditlog.IAuditLog;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.runtime.recovery.IMutationExecutionLedger;
import com.foundgine.core.execution.mutation.IMutationReconciler;

/**
 * Application-level Foundgine configuration.
 *
 * <p>This is the Java implementation for the corresponding Foundgine {@code FoundgineOptions}. The hosting layer is
 * intentionally framework-neutral; use {@link FoundgineServiceRegistry} to adapt registrations to
 * Spring, CDI, Micronaut, or another application container.
 */
public final class FoundgineOptions {
    private IMetadataCatalog metadata;
    private Consumer<com.foundgine.core.semantic.SemanticModelBuilder> semanticConfiguration;
    private SemanticAuthorizationConfiguration authorizationConfiguration;
    private SemanticAuthorizationContext authorizationContext = new SemanticAuthorizationContext();
    private SemanticModel model;
    private final LinkedHashMap<String, SemanticModel> models = new LinkedHashMap<>();
    private String defaultModelLabel;
    private final LinkedHashMap<String, ISemanticAuthorizationPolicy> modelAuthorizationPolicies = new LinkedHashMap<>();
    private final LinkedHashMap<String, com.foundgine.runtime.semantics.FoundgineMutationConfiguration> modelMutationConfigurations = new LinkedHashMap<>();
    private ISemanticAuthorizationPolicy authorizationPolicy;
    private IProviderPlanCache planCache;
    private com.foundgine.runtime.execution.IResultCache resultCache;
    private java.time.Duration resultCacheTtl = java.time.Duration.ofSeconds(30);
    private int resultCacheMaxRows = 1000;
    private String resultCacheNamespace;
    private byte[] resultCacheHandleSecret;
    private ISecurityWarrantKeyResolver warrantKeyResolver;
    private String expectedWarrantIssuer;
    private ISecurityWarrantReplayStore warrantReplayStore;
    private ISecurityWarrantRevocationStore warrantRevocationStore;
    private ISecurityWarrantDelegationTrustResolver warrantDelegationTrustResolver;
    private SecurityResourceLimits securityResourceLimits = new SecurityResourceLimits();
    private IExecutionAuthorizationRevalidator executionAuthorizationRevalidator;
    private BiFunction<
                    com.foundgine.core.semantic.authorization.SemanticAuthorizationEvidence,
                    CancellationToken,
                    ExecutionAuthorizationAuthorityState>
            executionAuthorizationAuthorityResolver;
    private MutationSchema mutationSchema;
    private com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider mutationProvider;
    private IAuditLog auditLog = new InMemoryAuditLog();
    private IMutationExecutionLedger mutationLedger;
    private boolean requireMutationApproval;
    public boolean requireMutationApproval() { return requireMutationApproval; }
    /** Refuse direct mutation execution on every protocol; only approved execution runs. */
    public FoundgineOptions requireMutationApproval(boolean value) { this.requireMutationApproval = value; return this; }
    private IMutationReconciler mutationReconciler;
    private java.time.Duration mutationLease;
    private com.foundgine.runtime.recovery.MutationRecoveryLeaseOptions mutationRecoveryLease;

    private final LinkedHashMap<Class<?>, IFoundgineCapability> enabledCapabilities =
            new LinkedHashMap<>();

    public IMetadataCatalog metadata() {
        return metadata;
    }

    public Consumer<com.foundgine.core.semantic.SemanticModelBuilder> semanticConfiguration() {
        return semanticConfiguration;
    }

    public SemanticAuthorizationConfiguration authorizationConfiguration() {
        return authorizationConfiguration;
    }

    public SemanticAuthorizationContext authorizationContext() {
        return authorizationContext;
    }

    public SemanticModel model() { return model; }

    /** Registers a named semantic model; the first model is not implicitly treated as the default. */
    public FoundgineOptions addModel(String label, SemanticModel semanticModel) {
        return addModel(label, semanticModel, false);
    }

    /** Registers a named semantic model; its label is independent of the content fingerprint. */
    public FoundgineOptions addModel(String label, SemanticModel semanticModel, boolean isDefault) {
        String key = com.foundgine.core.semantic.ModelVersionLabel.normalize(label);
        if (models.keySet().stream().anyMatch(x -> x.equalsIgnoreCase(key)))
            throw new IllegalArgumentException("Semantic model label '" + key + "' is already registered.");
        models.put(key, Objects.requireNonNull(semanticModel, "semanticModel"));
        if (isDefault) {
            if (defaultModelLabel != null) throw new IllegalStateException("Only one semantic model can be the default.");
            defaultModelLabel = key;
        }
        return this;
    }

    /** Registers a semantic model with an authorization policy isolated to that version. */
    public FoundgineOptions addModel(String label, SemanticModel semanticModel,
            ISemanticAuthorizationPolicy versionPolicy, boolean isDefault) {
        Objects.requireNonNull(versionPolicy, "versionPolicy");
        addModel(label, semanticModel, isDefault);
        modelAuthorizationPolicies.put(com.foundgine.core.semantic.ModelVersionLabel.normalize(label), versionPolicy);
        return this;
    }

    /** Binds a mutation schema and provider exclusively to an already registered model version. */
    public FoundgineOptions configureModelMutations(String label, MutationSchema schema,
            com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider provider) {
        String key = com.foundgine.core.semantic.ModelVersionLabel.normalize(label);
        if (!models.keySet().stream().anyMatch(x -> x.equalsIgnoreCase(key)))
            throw new IllegalArgumentException("Cannot configure mutations for unregistered semantic model '" + key + "'.");
        if (modelMutationConfigurations.keySet().stream().anyMatch(x -> x.equalsIgnoreCase(key)))
            throw new IllegalArgumentException("Mutation configuration for semantic model '" + key + "' is already registered.");
        modelMutationConfigurations.put(key, new com.foundgine.runtime.semantics.FoundgineMutationConfiguration(schema, provider));
        return this;
    }

    public FoundgineModelCatalog buildModelCatalog() {
        if (models.isEmpty()) return null;
        String selected = defaultModelLabel != null ? defaultModelLabel : models.size() == 1 ? models.keySet().iterator().next() : null;
        if (selected == null) throw new IllegalStateException("Multiple semantic models are registered; mark exactly one with isDefault=true.");
        return new FoundgineModelCatalog(models, selected, modelAuthorizationPolicies, modelMutationConfigurations);
    }


    public ISemanticAuthorizationPolicy authorizationPolicy() {
        return authorizationPolicy;
    }

    public IProviderPlanCache planCache() { return planCache; }
    public com.foundgine.runtime.execution.IResultCache resultCache() { return resultCache; }
    public java.time.Duration resultCacheTtl() { return resultCacheTtl; }
    public int resultCacheMaxRows() { return resultCacheMaxRows; }
    public String resultCacheNamespace() { return resultCacheNamespace; }
    public byte[] resultCacheHandleSecret() {
        return resultCacheHandleSecret == null ? null : resultCacheHandleSecret.clone();
    }

    public ISecurityWarrantKeyResolver warrantKeyResolver() {
        return warrantKeyResolver;
    }

    public String expectedWarrantIssuer() {
        return expectedWarrantIssuer;
    }

    public ISecurityWarrantReplayStore warrantReplayStore() {
        return warrantReplayStore;
    }

    public ISecurityWarrantRevocationStore warrantRevocationStore() {
        return warrantRevocationStore;
    }

    public ISecurityWarrantDelegationTrustResolver warrantDelegationTrustResolver() {
        return warrantDelegationTrustResolver;
    }

    public SecurityResourceLimits securityResourceLimits() {
        return securityResourceLimits;
    }

    public IExecutionAuthorizationRevalidator executionAuthorizationRevalidator() {
        return executionAuthorizationRevalidator;
    }

    public BiFunction<
                    SemanticAuthorizationEvidence,
                    CancellationToken,
                    ExecutionAuthorizationAuthorityState>
            executionAuthorizationAuthorityResolver() {
        return executionAuthorizationAuthorityResolver;
    }

    public MutationSchema mutationSchema() {
        return mutationSchema;
    }

    public com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider
            mutationProvider() {
        return mutationProvider;
    }

    public IAuditLog auditLog() { return auditLog; }
    /** Write-ahead ledger for idempotent mutations; null disables idempotency and recovery. */
    public IMutationExecutionLedger mutationLedger() { return mutationLedger; }
    /** Provider-side reconciler; when null the mutation provider is used if it implements the interface. */
    public IMutationReconciler mutationReconciler() { return mutationReconciler; }
    /** How long an execution may stay STARTED before recovery treats it as abandoned (null = engine default). */
    public java.time.Duration mutationLease() { return mutationLease; }

    /** Timing of the distributed recovery lease (duration, heartbeat, safety margin); null means the defaults. */
    public com.foundgine.runtime.recovery.MutationRecoveryLeaseOptions mutationRecoveryLease() { return mutationRecoveryLease; }

    public FoundgineOptions useMetadata(IMetadataCatalog metadata) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        return this;
    }

    public FoundgineOptions configureSemantics(
            Consumer<com.foundgine.core.semantic.SemanticModelBuilder> configure) {
        Objects.requireNonNull(configure, "configure");
        if (semanticConfiguration == null) semanticConfiguration = configure;
        else {
            Consumer<com.foundgine.core.semantic.SemanticModelBuilder> first =
                    semanticConfiguration;
            semanticConfiguration =
                    b -> {
                        first.accept(b);
                        configure.accept(b);
                    };
        }
        return this;
    }

    public FoundgineOptions configureAuthorization(
            Consumer<SemanticAuthorizationConfiguration> configure,
            SemanticAuthorizationContext context) {
        Objects.requireNonNull(configure, "configure");
        if (authorizationConfiguration == null)
            authorizationConfiguration = new SemanticAuthorizationConfiguration();
        configure.accept(authorizationConfiguration);
        if (context != null) authorizationContext = context;
        return this;
    }

    public FoundgineOptions configureAuthorization(
            Consumer<SemanticAuthorizationConfiguration> configure) {
        return configureAuthorization(configure, null);
    }

    public FoundgineOptions model(SemanticModel model) {
        this.model = Objects.requireNonNull(model);
        return this;
    }

    public FoundgineOptions authorizationPolicy(ISemanticAuthorizationPolicy policy) {
        this.authorizationPolicy = Objects.requireNonNull(policy);
        return this;
    }

    public FoundgineOptions planCache(IProviderPlanCache cache) { this.planCache = cache; return this; }

    /** Opt-in authorized result cache. Disabled unless a cache is explicitly supplied. */
    public FoundgineOptions resultCache(com.foundgine.runtime.execution.IResultCache cache) {
        this.resultCache = cache; return this;
    }
    public FoundgineOptions resultCacheTtl(java.time.Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) throw new IllegalArgumentException("resultCacheTtl must be positive");
        this.resultCacheTtl = ttl; return this;
    }
    public FoundgineOptions resultCacheMaxRows(int maxRows) {
        if (maxRows <= 0) throw new IllegalArgumentException("resultCacheMaxRows must be positive");
        this.resultCacheMaxRows = maxRows; return this;
    }

    /** Stable namespace shared by replicas; null retains a random per-engine namespace. */
    public FoundgineOptions resultCacheNamespace(String namespace) {
        if (namespace == null || namespace.isBlank())
            throw new IllegalArgumentException("resultCacheNamespace must not be blank");
        this.resultCacheNamespace = namespace;
        return this;
    }

    /** Shared HMAC key for portable result handles. Supply at least 32 random bytes from a secret manager. */
    public FoundgineOptions resultCacheHandleSecret(byte[] secret) {
        Objects.requireNonNull(secret, "secret");
        if (secret.length < 32) throw new IllegalArgumentException("resultCacheHandleSecret must contain at least 32 random bytes");
        this.resultCacheHandleSecret = secret.clone();
        return this;
    }

    public FoundgineOptions warrantKeyResolver(ISecurityWarrantKeyResolver resolver) {
        this.warrantKeyResolver = resolver;
        return this;
    }

    public FoundgineOptions expectedWarrantIssuer(String issuer) {
        this.expectedWarrantIssuer = issuer;
        return this;
    }

    public FoundgineOptions warrantReplayStore(ISecurityWarrantReplayStore store) {
        this.warrantReplayStore = store;
        return this;
    }

    public FoundgineOptions warrantRevocationStore(ISecurityWarrantRevocationStore store) {
        this.warrantRevocationStore = store;
        return this;
    }

    public FoundgineOptions warrantDelegationTrustResolver(
            ISecurityWarrantDelegationTrustResolver resolver) {
        this.warrantDelegationTrustResolver = resolver;
        return this;
    }

    public FoundgineOptions securityResourceLimits(SecurityResourceLimits limits) {
        this.securityResourceLimits = Objects.requireNonNull(limits);
        return this;
    }

    public FoundgineOptions executionAuthorizationRevalidator(
            IExecutionAuthorizationRevalidator value) {
        this.executionAuthorizationRevalidator = value;
        return this;
    }

    /**
     * Resolves the current trusted authority state immediately before provider dispatch.
     * Required whenever authorization evidence carries an authority version or authority
     * fingerprint; a missing current state for versioned evidence fails closed.
     */
    public FoundgineOptions executionAuthorizationAuthorityResolver(
            BiFunction<
                            SemanticAuthorizationEvidence,
                            CancellationToken,
                            ExecutionAuthorizationAuthorityState>
                    value) {
        this.executionAuthorizationAuthorityResolver = value;
        return this;
    }

    public FoundgineOptions mutationSchema(MutationSchema schema) {
        this.mutationSchema = schema;
        return this;
    }

    public FoundgineOptions mutationProvider(
            com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider provider) {
        this.mutationProvider = provider;
        return this;
    }

    /** Configures the append-only execution audit sink. Defaults to process-local memory. */
    public FoundgineOptions mutationLedger(IMutationExecutionLedger value) {
        this.mutationLedger = value;
        return this;
    }

    public FoundgineOptions mutationReconciler(IMutationReconciler value) {
        this.mutationReconciler = value;
        return this;
    }

    public FoundgineOptions mutationRecoveryLease(com.foundgine.runtime.recovery.MutationRecoveryLeaseOptions value) {
        this.mutationRecoveryLease = value;
        return this;
    }

    public FoundgineOptions mutationLease(java.time.Duration value) {
        this.mutationLease = value;
        return this;
    }

    public FoundgineOptions auditLog(IAuditLog value) {
        this.auditLog = Objects.requireNonNull(value, "auditLog");
        return this;
    }

    public <T extends IFoundgineCapability> FoundgineOptions enable(Class<T> type, T capability) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(capability, "capability");
        enabledCapabilities.remove(type);
        enabledCapabilities.put(type, capability);
        return this;
    }

    public FoundgineOptions enable(IFoundgineCapability capability) {
        Objects.requireNonNull(capability, "capability");
        Class<?> type = capability.getClass();
        enabledCapabilities.remove(type);
        enabledCapabilities.put(type, capability);
        return this;
    }

    public <T extends IFoundgineCapability> FoundgineOptions disable(Class<T> type) {
        enabledCapabilities.remove(type);
        return this;
    }

    public <T extends IFoundgineCapability> boolean isEnabled(Class<T> type) {
        return enabledCapabilities.containsKey(type);
    }

    public List<Class<?>> enabledCapabilities() {
        return List.copyOf(enabledCapabilities.keySet());
    }

    public void applyCapabilities(FoundgineServiceRegistry services) {
        FoundgineCapabilityContext context = new FoundgineCapabilityContext(this, services);
        for (IFoundgineCapability capability : enabledCapabilities.values())
            capability.configure(context);
    }
}
