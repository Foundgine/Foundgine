package com.foundgine.runtime;

import com.foundgine.runtime.execution.IResultCache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionAuthorizationAuthorityState;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionContextKeys;
import com.foundgine.core.execution.ExecutionEvidence;
import com.foundgine.core.execution.ExecutionEvidenceFactory;
import com.foundgine.core.execution.ExecutionIR;
import com.foundgine.core.execution.ExecutionIRBoundary;
import com.foundgine.core.execution.ExecutionIRCompiler;
import com.foundgine.core.execution.ExecutionReceipt;
import com.foundgine.core.execution.ExecutionReceiptFactory;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.execution.IExecutionAuthorizationRevalidator;
import com.foundgine.core.execution.IExecutionProvider;
import com.foundgine.core.execution.ResultCacheInfo;
import com.foundgine.core.execution.IProviderPlanCache;
import com.foundgine.core.execution.IProviderPlanCompiler;
import com.foundgine.core.execution.MemoryProviderPlanCache;
import com.foundgine.core.execution.ProviderPlan;
import com.foundgine.core.execution.ProviderPlanCacheExtensions;
import com.foundgine.core.execution.SecurityInvariantExecutionGate;
import com.foundgine.core.execution.SecurityInvariantProofGate;
import com.foundgine.runtime.authorization.SemanticExecutionAuthorizationRevalidator;
import com.foundgine.core.semantic.SemanticContractSnapshot;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.SemanticRequest;
import com.foundgine.core.semantic.SemanticVersionSet;
import com.foundgine.core.semantic.authorization.IExplicitNamedOperationPolicy;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.core.semantic.ir.SemanticReadNode;
import com.foundgine.runtime.authorization.ExportAuthorizationPolicy;
import com.foundgine.runtime.security.warrants.SecurityWarrantAuthorization;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationCapabilities;
import com.foundgine.runtime.authorization.SemanticAuthorizationCapabilityDiscovery;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationEvidence;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationResult;
import com.foundgine.runtime.authorization.SemanticAuthorizer;
import com.foundgine.core.semantic.capabilities.SemanticCapability;
import com.foundgine.core.semantic.capabilities.SemanticCapabilityContract;
import com.foundgine.runtime.capabilities.SemanticCapabilityContractDiscovery;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.core.semantic.intent.ReadIntentCompiler;
import com.foundgine.core.semantic.ir.SemanticOperation;
import com.foundgine.core.semantic.ir.SemanticOperationCompiler;
import com.foundgine.core.semantic.planning.IPlanOptimizer;
import com.foundgine.core.semantic.planning.IPlanner;
import com.foundgine.core.semantic.planning.PlanInspector;
import com.foundgine.core.semantic.planning.Planner;
import com.foundgine.core.semantic.planning.SecurityInvariantPlanRequirements;
import com.foundgine.core.semantic.planning.SemanticPlan;
import com.foundgine.core.semantic.planning.SemanticPlanFingerprint;
import com.foundgine.core.semantic.planning.SemanticPlanNode;
import com.foundgine.core.semantic.planning.SemanticPlanOptimizationResult;
import com.foundgine.core.semantic.planning.SemanticPlanOptimizer;
import com.foundgine.core.semantic.resolution.SemanticRequestResolver;
import com.foundgine.runtime.security.SecurityCapabilityComposition;
import com.foundgine.core.semantic.security.SecurityCapabilityCompositionResult;
import com.foundgine.core.semantic.security.SecurityInvariantContractValidator;
import com.foundgine.core.semantic.security.SecurityInvariantRegistry;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.execution.SecurityResourceLimitValidator;
import com.foundgine.core.semantic.security.execution.SecurityResourceLimits;
import com.foundgine.core.semantic.security.warrants.ISecurityWarrantKeyResolver;
import com.foundgine.core.semantic.security.warrants.ISecurityWarrantReplayStore;
import com.foundgine.core.semantic.security.warrants.ISecurityWarrantRevocationStore;
import com.foundgine.core.semantic.security.warrants.ISecurityWarrantDelegationTrustResolver;
import com.foundgine.core.semantic.security.warrants.SecurityWarrant;
import com.foundgine.runtime.security.warrants.SecurityWarrantExecutionTrust;
import com.foundgine.runtime.security.warrants.SecurityWarrantReplayGuard;
import com.foundgine.runtime.security.warrants.SecurityWarrantRevocationGuard;
import com.foundgine.core.semantic.security.warrants.SecurityWarrantRevocationSnapshot;
import com.foundgine.runtime.security.warrants.SecurityWarrantVerifier;
import com.foundgine.runtime.controlplane.auditlog.AuditEvent;
import com.foundgine.runtime.controlplane.auditlog.IAuditLog;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;

import java.time.Instant;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;

/**
 * Java implementation corresponding to {@code Foundgine.Runtime.FoundgineEngine}.
 *
 * <p>Application-facing facade over the Foundgine semantic execution pipeline. Applications
 * normally obtain this through {@link FoundgineOptions} / {@code FoundgineBuilder} rather than
 * constructing it directly.
 *
 * <p><b>Java implementation notes:</b>
 *
 * <ul>
 *   <li>The C# {@code Func<SemanticAuthorizationEvidence, CancellationToken,
 *       ValueTask<ExecutionAuthorizationAuthorityState?>>} authority resolver is represented as a
 *       synchronous {@link BiFunction} returning a nullable {@link
 *       ExecutionAuthorizationAuthorityState}, matching this implementation's existing decision (see {@link
 *       IExecutionAuthorizationRevalidator}) to make execution-time authority revalidation a
 *       synchronous, fail-closed check rather than an awaited call. A caller whose authority source
 *       is genuinely remote/async should resolve it before calling {@code executeAsync} and supply
 *       it via a resolver that reads a pre-fetched value.
 *   <li>The C# {@code async}/{@code await} pipeline is represented as ordinary synchronous Java methods
 *       (resolution, compilation, authorization, planning and caching are all CPU-bound here) that
 *       only return a {@link CompletionStage} at the single true asynchronous boundary: the call to
 *       {@link IExecutionProvider#executeAsync}. Evidence/receipt enrichment, which in C# happens
 *       after the {@code await}, is represented as a {@code thenApply} continuation on that stage.
 *   <li>C#'s {@code JsonSerializer.Serialize(request)} (System.Text.Json) is implemented using the
 *       Jackson {@link ObjectMapper} already used elsewhere in this implementation (see {@code
 *       JsonReadIntentAdapter}); the exact JSON text differs from the C# serializer; it is only
 *       ever hashed for a same-process intent fingerprint, and hashing does not need to be stable
 *       across languages.
 * </ul>
 */
public final class FoundgineEngine implements IFoundgine, IFoundgineResultHandles, IFoundgineExportExecutor {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectMapper CANONICAL_MAPPER = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private final SemanticModel model;
    private final SemanticContractSnapshot contract;
    private final ISemanticAuthorizationPolicy authorizationPolicy;
    private final IPlanner planner;
    private final IPlanOptimizer planOptimizer;
    private final IProviderPlanCompiler compiler;
    private final IExecutionProvider provider;
    private final IProviderPlanCache planCache;
    private final SemanticVersionSet versions;
    private final SemanticCapabilityContract securityContract;
    private final ISecurityWarrantKeyResolver warrantKeyResolver;
    private final String expectedWarrantIssuer;
    private final ISecurityWarrantReplayStore warrantReplayStore;
    private final ISecurityWarrantRevocationStore warrantRevocationStore;
    private final ISecurityWarrantDelegationTrustResolver warrantDelegationTrustResolver;
    private final SecurityResourceLimits securityResourceLimits;
    private final IExecutionAuthorizationRevalidator executionAuthorizationRevalidator;
    private final IAuditLog auditLog;
    private final BiFunction<
                    SemanticAuthorizationEvidence,
                    CancellationToken,
                    ExecutionAuthorizationAuthorityState>
            executionAuthorizationAuthorityResolver;
    private final String cacheNamespace;
    private final IResultCache resultCache;
    private final Duration resultCacheTtl;
    private final int resultCacheMaxRows;
    private final byte[] handleSecret;
    private static final String HANDLE_PREFIX = "fgr1.";
    private static final String HANDLE_DENIED = "The result handle is invalid or has expired.";

    FoundgineEngine(
            FoundgineOptions options,
            SemanticContractSnapshot contract,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider) {
        this(options, contract, compiler, provider, null);
    }

    FoundgineEngine(
            FoundgineOptions options,
            SemanticContractSnapshot contract,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider,
            SemanticModel modelOverride) {
        this(options, contract, compiler, provider, modelOverride, null);
    }

    FoundgineEngine(
            FoundgineOptions options,
            SemanticContractSnapshot contract,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider,
            SemanticModel modelOverride,
            ISemanticAuthorizationPolicy authorizationPolicyOverride) {
        Objects.requireNonNull(options, "options");
        this.model = modelOverride != null ? modelOverride : options.model();
        if (this.model == null)
            throw new IllegalStateException("FoundgineOptions.model() must be configured.");
        this.contract = Objects.requireNonNull(contract, "contract");
        this.authorizationPolicy = authorizationPolicyOverride != null ? authorizationPolicyOverride : options.authorizationPolicy();
        if (this.authorizationPolicy == null)
            throw new IllegalStateException(
                    "FoundgineOptions.authorizationPolicy() must be configured.");
        this.planner = new Planner();
        this.planOptimizer = new SemanticPlanOptimizer();
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.planCache = options.planCache() != null ? options.planCache() : new MemoryProviderPlanCache();
        this.resultCache = options.resultCache();
        this.resultCacheTtl = options.resultCacheTtl();
        this.resultCacheMaxRows = options.resultCacheMaxRows();
        String configuredNamespace = options.resultCacheNamespace() != null
                ? options.resultCacheNamespace()
                : UUID.randomUUID().toString().replace("-", "");
        byte[] configuredHandleSecret = options.resultCacheHandleSecret();
        byte[] baseSecret = configuredHandleSecret != null ? configuredHandleSecret : new byte[32];
        if (configuredHandleSecret == null) new java.security.SecureRandom().nextBytes(baseSecret);
        if (baseSecret.length < 32)
            throw new IllegalArgumentException("resultCacheHandleSecret must contain at least 32 random bytes");
        this.versions = SemanticVersionSet.forModel(this.model);
        if (modelOverride != null) {
            // Partition shared distributed caches and portable handles by immutable model identity.
            String partition = this.versions.semanticModelVersion();
            this.cacheNamespace = configuredNamespace + ":" + partition;
            try {
                javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                mac.init(new javax.crypto.spec.SecretKeySpec(baseSecret, "HmacSHA256"));
                this.handleSecret = mac.doFinal(partition.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (java.security.GeneralSecurityException e) {
                throw new IllegalStateException("Unable to derive version-scoped result handle key", e);
            }
        } else {
            this.cacheNamespace = configuredNamespace;
            this.handleSecret = baseSecret;
        }
        this.securityContract =
                SemanticCapabilityContractDiscovery.describe(this.model, this.authorizationPolicy);
        SecurityInvariantContractValidator.ensureContractValid(this.securityContract);
        this.warrantKeyResolver = options.warrantKeyResolver();
        this.expectedWarrantIssuer = options.expectedWarrantIssuer();
        this.warrantReplayStore = options.warrantReplayStore();
        this.warrantRevocationStore = options.warrantRevocationStore();
        this.warrantDelegationTrustResolver = options.warrantDelegationTrustResolver();
        this.securityResourceLimits =
                options.securityResourceLimits() != null
                        ? options.securityResourceLimits()
                        : new SecurityResourceLimits();
        this.executionAuthorizationRevalidator =
                options.executionAuthorizationRevalidator() != null
                        ? options.executionAuthorizationRevalidator()
                        : new SemanticExecutionAuthorizationRevalidator();
        this.executionAuthorizationAuthorityResolver =
                options.executionAuthorizationAuthorityResolver();
        this.auditLog = options.auditLog() != null ? options.auditLog() : new InMemoryAuditLog();
        this.securityResourceLimits.validate();
    }

    /**
     * Convenience overload for callers (largely tests) that build {@link FoundgineOptions} directly
     * and do not already hold a frozen {@link SemanticContractSnapshot}. The snapshot is derived
     * from {@link FoundgineOptions#model()} the same way the Hosting builder does at startup.
     */
    FoundgineEngine(
            FoundgineOptions options, IProviderPlanCompiler compiler, IExecutionProvider provider) {
        this(options, createContract(options), compiler, provider);
    }

    private static SemanticContractSnapshot createContract(FoundgineOptions options) {
        Objects.requireNonNull(options, "options");
        SemanticModel model = options.model();
        if (model == null)
            throw new IllegalStateException("FoundgineOptions.model() must be configured.");
        return model.freeze().createSnapshot();
    }

    /**
     * Internal-compatible constructor for adapters/tests that intentionally provide the
     * orchestration components themselves.
     */
    FoundgineEngine(
            SemanticModel model,
            ISemanticAuthorizationPolicy authorizationPolicy,
            IPlanner planner,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider,
            IProviderPlanCache planCache) {
        this.model = Objects.requireNonNull(model, "model");
        this.contract = this.model.freeze().createSnapshot();
        this.authorizationPolicy =
                Objects.requireNonNull(authorizationPolicy, "authorizationPolicy");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.planOptimizer = new SemanticPlanOptimizer();
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.planCache = planCache != null ? planCache : new MemoryProviderPlanCache();
        this.cacheNamespace = UUID.randomUUID().toString().replace("-", "");
        this.handleSecret = new byte[32];
        new java.security.SecureRandom().nextBytes(this.handleSecret);
        this.resultCache = null;
        this.resultCacheTtl = Duration.ofSeconds(30);
        this.resultCacheMaxRows = 1000;
        this.versions = SemanticVersionSet.forModel(this.model);
        this.securityContract =
                SemanticCapabilityContractDiscovery.describe(this.model, this.authorizationPolicy);
        SecurityInvariantContractValidator.ensureContractValid(this.securityContract);
        this.warrantKeyResolver = null;
        this.expectedWarrantIssuer = null;
        this.warrantReplayStore = null;
        this.warrantRevocationStore = null;
        this.warrantDelegationTrustResolver = null;
        this.securityResourceLimits = new SecurityResourceLimits();
        this.executionAuthorizationRevalidator = new SemanticExecutionAuthorizationRevalidator();
        this.executionAuthorizationAuthorityResolver = null;
        this.auditLog = new InMemoryAuditLog();
    }

    FoundgineEngine(
            SemanticModel model,
            ISemanticAuthorizationPolicy authorizationPolicy,
            IPlanner planner,
            IProviderPlanCompiler compiler,
            IExecutionProvider provider) {
        this(model, authorizationPolicy, planner, compiler, provider, null);
    }

    @Override
    public SemanticAuthorizationCapabilities describeCapabilities() {
        return SemanticAuthorizationCapabilityDiscovery.describe(model, authorizationPolicy);
    }

    @Override
    public SemanticCapabilityContract describeCapabilityContract() {
        return SemanticCapabilityContractDiscovery.describe(model, authorizationPolicy);
    }

    @Override
    public SemanticCapabilityContract describeCapabilityContract(
            SecurityExecutionContext security) {
        Objects.requireNonNull(security, "security");
        validateDiscoveryWarrant(security);

        SemanticCapabilityContract contract =
                SemanticCapabilityContractDiscovery.describe(model, authorizationPolicy);
        List<SemanticCapability> visible =
                contract.capabilities().stream()
                        .filter(
                                capability ->
                                        com.foundgine.runtime.security.warrants.SecurityWarrantAuthorization.allows(
                                                security.warrant(),
                                                security.subject(),
                                                security.audience(),
                                                capability.id(),
                                                capability.operation(),
                                                security.tenant(),
                                                security.resourceScope()))
                        .toList();

        return new SemanticCapabilityContract(contract.version(), visible);
    }

    private void validateDiscoveryWarrant(SecurityExecutionContext security) {
        if (warrantKeyResolver == null)
            throw new IllegalStateException(
                    "Warrant-backed capability discovery requires a warrant key resolver.");

        Instant now = Instant.now();
        verifyWarrantTrust(security, now);
        validateWarrantRevocation(security, now);
    }

    @Override
    public SemanticVersionSet describeVersionSet() {
        return versions;
    }

    @Override
    public CompletionStage<ExecutionResult> executeByHandleAsync(String handle, SecurityExecutionContext security,
            ExecutionContext context, CancellationToken cancellationToken) {
        if (handle == null || handle.isBlank()) throw new IllegalArgumentException("handle must not be blank");
        if (resultCache == null) throw new UnsupportedOperationException("Result handles require FoundgineOptions.resultCache() to be configured.");
        authenticateBeforeDiscovery(security);
        var stored = resultCache.tryGetHandle(handle);
        if (stored == null || !constantTimeEquals(stored.partition(), authorityPartition(security)))
            throw new SecurityException(HANDLE_DENIED);
        SemanticRequest saved = stored.request();
        SemanticRequest replay = new SemanticRequest(saved.root(), saved.selections(), saved.options(), security);
        return executeAsync(replay, context, cancellationToken);
    }

    private static boolean constantTimeEquals(String left, String right) {
        return java.security.MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static String authorityPartition(SecurityExecutionContext security) {
        if (security == null) return "anonymous";
        return hashParts("authority", security.subject(), security.audience(),
                security.tenant() == null ? "-" : security.tenant(),
                security.resourceScope() == null ? "-" : security.resourceScope());
    }

    private String ensureHandle(SemanticRequest request, String partition, SemanticPlan plan, String authorizationFingerprint) {
        byte[] mac = hmac(hashParts(partition, authorizationFingerprint, SemanticPlanFingerprint.create(plan)));
        byte[] truncated = java.util.Arrays.copyOf(mac, 16);
        String token = HANDLE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(truncated);
        if (resultCache.tryGetHandle(token) == null) {
            SemanticRequest withoutSecurity = new SemanticRequest(request.root(), request.selections(), request.options(), null);
            resultCache.setHandle(token, new IResultCache.ResultHandle(withoutSecurity, partition, Instant.EPOCH), resultCacheTtl);
        }
        return token;
    }

    private byte[] hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(handleSecret, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Unable to create result handle.", e); }
    }

    private static String hashParts(String... parts) {
        StringBuilder value = new StringBuilder();
        for (String part : parts) value.append(part.length()).append(':').append(part).append('|');
        return ExecutionEvidenceFactory.hash(value.toString());
    }

    @Override
    public DryRunResult dryRun(SemanticRequest request) {
        return dryRunCore(request, false);
    }

    private DryRunResult dryRunCore(SemanticRequest request, boolean export) {
        Objects.requireNonNull(request, "request");
        SecurityResourceLimitValidator.validate(request, securityResourceLimits);

        authenticateBeforeDiscovery(request);
        var graph = new SemanticRequestResolver(contract).resolve(request);
        SemanticOperation semanticOperation = SemanticOperationCompiler.compile(graph);
        validateWarrant(request, semanticOperation, false);
        var policy = export ? exportPolicy(request, semanticOperation) : authorizationPolicy;
        SemanticAuthorizationResult authorization =
                new SemanticAuthorizer(policy)
                        .authorizeWithEvidence(contract, semanticOperation);
        if (export) ensureNothingDropped(semanticOperation.root(), authorization.operation().root());
        authorization.ensureMatches(contract);
        SemanticPlan plan = buildSecuredPlan(authorization);
        return new DryRunResult(PlanInspector.inspect(plan));
    }

    @Override
    public PlanApproval approvePlan(SemanticRequest request, String approvedBy) {
        return approvePlanCore(request, approvedBy, false);
    }

    @Override
    public PlanApproval approveExportPlan(SemanticRequest request, String approvedBy) {
        return approvePlanCore(request, approvedBy, true);
    }

    private PlanApproval approvePlanCore(SemanticRequest request, String approvedBy, boolean export) {
        Objects.requireNonNull(request, "request");
        if (approvedBy == null || approvedBy.isBlank())
            throw new IllegalArgumentException("approvedBy must not be null or blank");

        DryRunResult dryRun = dryRunCore(request, export);
        return new PlanApproval(
                request,
                UUID.randomUUID().toString().replace("-", ""),
                dryRun.inspection().planFingerprint(),
                versions.semanticModelVersion(),
                versions.capabilityContractVersion(),
                versions.capabilityVersion(),
                versions.intentVersion(),
                versions.planVersion(),
                approvedBy,
                Instant.now());
    }

    @Override
    public CompletionStage<ExecutionResult> executeApprovedAsync(
            PlanApproval approval, ExecutionContext context, CancellationToken cancellationToken) {
        return executeApprovedCore(approval, context, cancellationToken, false);
    }

    @Override
    public CompletionStage<ExecutionResult> executeApprovedExportAsync(
            PlanApproval approval, ExecutionContext context, CancellationToken cancellationToken) {
        return executeApprovedCore(approval, context, cancellationToken, true);
    }

    private CompletionStage<ExecutionResult> executeApprovedCore(PlanApproval approval, ExecutionContext context,
            CancellationToken cancellationToken, boolean export) {
        Objects.requireNonNull(approval, "approval");
        try {
        SecurityResourceLimitValidator.validate(approval.request(), securityResourceLimits);

        if (!versions.semanticModelVersion().equals(approval.semanticModelVersion())
                || approval.capabilityContractVersion() != versions.capabilityContractVersion()
                || approval.capabilityVersion() != versions.capabilityVersion()
                || approval.intentVersion() != versions.intentVersion()
                || approval.planVersion() != versions.planVersion()) {
            throw new IllegalStateException(
                    "The approval was created against an incompatible semantic version set. Re-run"
                            + " dry-run and obtain a new approval.");
        }

        authenticateBeforeDiscovery(approval.request());
        var graph = new SemanticRequestResolver(contract).resolve(approval.request());
        SemanticOperation semanticOperation = SemanticOperationCompiler.compile(graph);
        // Export checks run before the warrant nonce is consumed, so a refusal does not use it up.
        var policy = export ? exportPolicy(approval.request(), semanticOperation) : authorizationPolicy;
        validateWarrant(approval.request(), semanticOperation, true);
        SemanticAuthorizationResult authorization =
                new SemanticAuthorizer(policy)
                        .authorizeWithEvidence(contract, semanticOperation);
        if (export) ensureNothingDropped(semanticOperation.root(), authorization.operation().root());
        authorization.ensureMatches(contract);
        SemanticPlan plan = buildSecuredPlan(authorization);
        String currentFingerprint = SemanticPlanFingerprint.create(plan);

        if (!currentFingerprint.equals(approval.planFingerprint())) {
            throw new IllegalStateException(
                    "The approved plan no longer matches the current authorized plan. Re-run"
                            + " dry-run and obtain a new approval.");
        }

        ExecutionIR executionIr = ExecutionIRCompiler.compile(plan);
        String cacheKey = buildProviderPlanCacheKey(plan, approval.request().security());
        ProviderPlan providerPlan =
                ProviderPlanCacheExtensions.getOrAdd(
                        planCache,
                        cacheKey,
                        () ->
                                SecurityInvariantProofGate.attachAndValidate(
                                        compiler.compile(executionIr), executionIr, compiler));

        ExecutionContext executionContext =
                attachPaginationContext(plan, context != null ? context : ExecutionContext.EMPTY);
        return executeAndEnrichEvidenceAsync(
                approval.request(),
                plan,
                providerPlan,
                executionContext,
                executionIr,
                cancellationToken,
                approval,
                authorization.evidence());
        } catch (RuntimeException failure) {
            recordReadDenied(approval.request().security(), context, failure);
            throw failure;
        }
    }

    @Override
    public CompletionStage<ExecutionResult> executeAsync(
            ReadIntent intent, ExecutionContext context, CancellationToken cancellationToken) {
        Objects.requireNonNull(intent, "intent");
        SemanticRequest request;
        try {
            authenticateBeforeDiscovery(intent.security());
            request = new ReadIntentCompiler(model).compile(intent);
        } catch (RuntimeException failure) {
            recordReadDenied(intent.security(), context, failure);
            throw failure;
        }
        return executeAsync(request, context, cancellationToken);
    }

    @Override
    public CompletionStage<ExecutionResult> executeAsync(
            SemanticRequest request,
            ExecutionContext context,
            CancellationToken cancellationToken) {
        Objects.requireNonNull(request, "request");
        try {
            SecurityResourceLimitValidator.validate(request, securityResourceLimits);
            authenticateBeforeDiscovery(request);
            var graph = new SemanticRequestResolver(contract).resolve(request);
            SemanticOperation semanticOperation = SemanticOperationCompiler.compile(graph);
            validateWarrant(request, semanticOperation, true);
            SemanticAuthorizationResult authorization =
                    new SemanticAuthorizer(authorizationPolicy)
                            .authorizeWithEvidence(contract, semanticOperation);
            authorization.ensureMatches(contract);
            SemanticPlan plan = buildSecuredPlan(authorization);
            ExecutionIR executionIr = ExecutionIRCompiler.compile(plan);
            String cacheKey = buildProviderPlanCacheKey(plan, request.security());
            ProviderPlan providerPlan =
                    ProviderPlanCacheExtensions.getOrAdd(
                            planCache,
                            cacheKey,
                            () ->
                                    SecurityInvariantProofGate.attachAndValidate(
                                            compiler.compile(executionIr), executionIr, compiler));

            ExecutionContext executionContext =
                    attachPaginationContext(plan, context != null ? context : ExecutionContext.EMPTY);

            return executeAndEnrichEvidenceAsync(
                    request,
                    plan,
                    providerPlan,
                    executionContext,
                    executionIr,
                    cancellationToken,
                    null,
                    authorization.evidence());
        } catch (RuntimeException failure) {
            recordReadDenied(request.security(), context, failure);
            throw failure;
        }
    }

    private void recordReadDenied(SecurityExecutionContext security, ExecutionContext context,
            RuntimeException failure) {
        String correlationId = correlationId(context);
        auditLog.record(AuditEvent.createCorrelated(
                AuditEvent.AuditCategory.READ_DENIED, "semantic_read",
                security == null ? null : security.subject(),
                security == null ? null : security.tenant(),
                ExecutionEvidenceFactory.hash(failure.getClass().getName()),
                "Read execution denied before provider dispatch: " + failure.getClass().getSimpleName(),
                correlationId));
    }

    private String buildProviderPlanCacheKey(SemanticPlan plan, SecurityExecutionContext security) {
        // Paging values are part of the key: a compiled plan holds its page size and cursor, and is bound to
        // the Execution IR it was compiled from. The shape key, which leaves them out, is not enough here.
        String shape = SemanticPlanFingerprint.create(plan);

        // Security-bearing requests are partitioned by the exact warrant digest.
        // The compiled provider plan may be semantically identical across callers,
        // but an authority-bearing cache entry must never become an authority
        // confused cache artifact. This is deliberately conservative: warrant
        // changes create a new cache partition rather than relying on inferred
        // equivalence of grants/constraints.
        return security == null
                ? cacheNamespace + ":" + shape
                : cacheNamespace + ":authority:" + security.authorityCachePartition() + ":" + shape;
    }

    /**
     * Tenant-first gate. Runs before the request is resolved against the semantic model, so an
     * unauthenticated or wrong-tenant caller can never use resolver errors to probe entity, field
     * or relationship names. Denials are deliberately generic and carry no schema detail.
     */
    private void authenticateBeforeDiscovery(SemanticRequest request) {
        authenticateBeforeDiscovery(request.security());
    }

    private void authenticateBeforeDiscovery(SecurityExecutionContext security) {
        if (security == null) return;

        validateDiscoveryWarrant(security);

        var warrant = security.warrant();
        var tenants = warrant.constraints().allowedTenants();
        if (!warrant.subject().equals(security.subject())
                || (!tenants.isEmpty()
                        && (security.tenant() == null || !tenants.contains(security.tenant()))))
            throw new SecurityException(
                    "The warrant does not authorize the requested subject or tenant scope.");
    }

    private void verifyWarrantTrust(SecurityExecutionContext security, Instant now) {
        SecurityWarrant warrant = security.warrant();
        boolean delegated = warrant.parentId() != null
                || warrant.parentDigest() != null
                || !warrant.delegationPath().isEmpty();
        if (delegated || security.delegationChain() != null) {
            if (expectedWarrantIssuer == null || expectedWarrantIssuer.isBlank())
                throw new IllegalStateException(
                        "Delegated warrant execution requires an explicitly configured root issuer.");
            SecurityWarrantExecutionTrust.verify(
                    warrant, warrantKeyResolver, expectedWarrantIssuer, security.audience(), now,
                    security.delegationChain(), warrantDelegationTrustResolver, security.tenant());
            return;
        }
        SecurityWarrantVerifier.verify(
                warrant, warrantKeyResolver, now, expectedWarrantIssuer, security.audience());
    }

    private SecurityWarrantRevocationSnapshot validateWarrantRevocation(
            SecurityExecutionContext security, Instant now) {
        if (warrantRevocationStore == null)
            throw new IllegalStateException(
                    "Warrant-backed discovery and execution require a warrant revocation store; refusing to run without current revocation state.");
        return SecurityWarrantRevocationGuard.validate(
                security.warrant(), warrantRevocationStore, now);
    }

    private void validateWarrant(
            SemanticRequest request, SemanticOperation operation, boolean consumeReplay) {
        SecurityExecutionContext security = request.security();
        if (security == null) return;

        if (warrantKeyResolver == null)
            throw new IllegalStateException(
                    "A security warrant was supplied, but no warrant key resolver is configured.");

        Instant now = Instant.now();
        verifyWarrantTrust(security, now);
        validateWarrantRevocation(security, now);

        List<SemanticCapability> capabilities = new ArrayList<>();
        for (var node : traverseDepthFirst(operation.root())) {
            securityContract.capabilities().stream()
                    .filter(
                            c ->
                                    c.targetEntityId().equals(node.entityId())
                                            && "read".equals(c.operation()))
                    .findFirst()
                    .ifPresent(capabilities::add);
        }

        if (capabilities.isEmpty())
            throw new IllegalStateException(
                    "No security capability contract exists for root entity '"
                            + operation.root().entityId()
                            + "' and its semantic composition.");

        List<String> requestedFields = new ArrayList<>();
        for (var node : traverseDepthFirst(operation.root())) {
            for (var fieldId : node.fields()) {
                model.tryGet(
                        node.entityId(),
                        entity ->
                                entity.fields().stream()
                                        .filter(f -> f.id().equals(fieldId))
                                        .findFirst()
                                        .ifPresent(f -> requestedFields.add(f.name())));
            }
        }

        SecurityCapabilityCompositionResult composition =
                SecurityCapabilityComposition.validate(
                        capabilities,
                        security.warrant(),
                        security.subject(),
                        security.audience(),
                        security.tenant(),
                        security.resourceScope(),
                        requestedFields,
                        request.options() != null && request.options().limit() != null
                                ? Long.valueOf(request.options().limit())
                                : null,
                        null);

        if (!composition.isSatisfied()) throw new SecurityException(composition.failureReason());

        if (consumeReplay) {
            if (warrantReplayStore == null)
                throw new IllegalStateException(
                        "Executing a warrant-backed request requires a warrant replay store.");
            SecurityWarrantReplayGuard.consume(
                    security.warrant(), warrantReplayStore, Instant.now());
        }
    }

    /**
     * Canonical text hashed into the intent fingerprint. The security context carries a signed
     * warrant with {@link java.time.Instant} fields, which the plain mapper cannot serialize, so a
     * security-bearing request is serialized without its context and the context's authority
     * partition (which embeds the full warrant digest) is appended. Requests without a security
     * context serialize exactly as before.
     */
    private static String intentFingerprintSource(SemanticRequest request) throws Exception {
        SecurityExecutionContext security = request.security();
        if (security == null) return MAPPER.writeValueAsString(request);
        SemanticRequest withoutSecurity =
                new SemanticRequest(request.root(), request.selections(), request.options(), null);
        return MAPPER.writeValueAsString(withoutSecurity)
                + "|authority:"
                + security.authorityCachePartition();
    }

    private static List<com.foundgine.core.semantic.ir.SemanticReadNode> traverseDepthFirst(
            com.foundgine.core.semantic.ir.SemanticReadNode node) {
        List<com.foundgine.core.semantic.ir.SemanticReadNode> result = new ArrayList<>();
        result.add(node);
        for (var child : node.children()) result.addAll(traverseDepthFirst(child));
        return result;
    }

    private ISemanticAuthorizationPolicy exportPolicy(SemanticRequest request, SemanticOperation operation) {
        if (!(authorizationPolicy instanceof IExplicitNamedOperationPolicy explicitPolicy))
            throw new SecurityException(
                    "Export requires an authorization policy that grants named operations explicitly.");

        SecurityExecutionContext security = request.security();
        if (security != null) {
            // A warrant delegating read only (for example to an agent) does not delegate export.
            for (var node : traverseDepthFirst(operation.root())) {
                String[] name = new String[1];
                if (!model.tryGet(node.entityId(), entity -> name[0] = entity.name())
                        || !SecurityWarrantAuthorization.allows(security.warrant(), security.subject(),
                                security.audience(), name[0] + ".Export", "export", security.tenant(),
                                security.resourceScope()))
                    throw new SecurityException("The warrant does not grant export.");
            }
        }
        return new ExportAuthorizationPolicy(explicitPolicy, model);
    }

    /**
     * Ordinary reads leave out what the caller may not see. An export is refused instead, so that an approver never
     * signs off a request that differs from what would be exported.
     */
    private static void ensureNothingDropped(SemanticReadNode requested, SemanticReadNode authorized) {
        if (!new java.util.HashSet<>(authorized.fields()).containsAll(requested.fields())
                || requested.children().size() != authorized.children().size())
            throw new SecurityException("Export refused: part of the request is not permitted.");
        for (int i = 0; i < requested.children().size(); i++)
            ensureNothingDropped(requested.children().get(i), authorized.children().get(i));
    }

    private SemanticPlan buildSecuredPlan(SemanticAuthorizationResult authorization) {
        Objects.requireNonNull(authorization, "authorization");
        authorization.ensureMatches(contract);

        SemanticPlan planned = planner.plan(contract, authorization);
        SemanticPlanOptimizationResult optimized = planOptimizer.optimize(planned);
        if (!optimized.securityProof().isSatisfied())
            throw new IllegalStateException(
                    "The optimized semantic plan does not carry a satisfied security-preservation"
                            + " proof.");

        SemanticCapability capability =
                securityContract.capabilities().stream()
                        .filter(
                                c ->
                                        c.targetEntityId()
                                                        .equals(
                                                                authorization
                                                                        .operation()
                                                                        .root()
                                                                        .entityId())
                                                && "read".equals(c.operation()))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "No security capability contract exists for root"
                                                        + " entity '"
                                                        + authorization
                                                                .operation()
                                                                .root()
                                                                .entityId()
                                                        + "' and operation 'read'."));

        SemanticPlan plan =
                SecurityInvariantPlanRequirements.attach(
                        optimized.plan(), capability.effectiveSecurityInvariants());
        if (plan.effectiveSecurityInvariants().isEmpty())
            throw new IllegalStateException(
                    "The semantic execution contract is empty; no executable plan may be"
                            + " produced.");

        for (String id : plan.effectiveSecurityInvariants())
            if (!SecurityInvariantRegistry.contains(id))
                throw new IllegalStateException(
                        "The semantic plan contains unknown security invariant '" + id + "'.");

        return plan;
    }

    private CompletionStage<ExecutionResult> executeAndEnrichEvidenceAsync(
            SemanticRequest request,
            SemanticPlan plan,
            ProviderPlan providerPlan,
            ExecutionContext context,
            ExecutionIR executionIr,
            CancellationToken cancellationToken,
            PlanApproval approval,
            SemanticAuthorizationEvidence authorizationEvidence) {
        SecurityInvariantExecutionGate.ensureExecutable(providerPlan, executionIr);

        if (authorizationEvidence == null)
            throw new IllegalStateException(
                    "Executable semantic plans require authorization evidence bound to the same"
                            + " semantic contract.");

        var binding = plan.authorizationBinding();
        if (binding == null)
            throw new IllegalStateException(
                    "Executable semantic plans require an authorization binding.");
        binding.ensureMatches(contract, authorizationEvidence);

        // Final authorization check immediately before provider execution. This is
        // intentionally after cache lookup and provider-plan construction so a
        // previously valid artifact cannot bypass the current authority state.
        ExecutionAuthorizationAuthorityState currentAuthority =
                executionAuthorizationAuthorityResolver == null
                        ? null
                        : executionAuthorizationAuthorityResolver.apply(
                                authorizationEvidence, cancellationToken);
        if (executionAuthorizationAuthorityResolver != null && currentAuthority == null)
            throw new IllegalStateException(
                    "The configured execution authorization authority resolver returned no current"
                            + " authority state; execution fails closed before provider dispatch.");
        executionAuthorizationRevalidator.validate(
                contract, authorizationEvidence, currentAuthority, cancellationToken);

        ExecutionIRBoundary.ensureProviderPlan(contract, executionIr, providerPlan, authorizationEvidence);

        context.ensureWithinDeadline();
        Instant startedAt = Instant.now();
        SecurityWarrantRevocationSnapshot revocationSnapshot = null;
        if (request.security() != null) {
            // Revalidate the complete signature/delegation boundary immediately before dispatch.
            verifyWarrantTrust(request.security(), startedAt);
            revocationSnapshot = validateWarrantRevocation(request.security(), startedAt);
        }
        final SecurityWarrantRevocationSnapshot dispatchRevocationSnapshot = revocationSnapshot;
        String resultKey = null;
        String resultHandle = null;
        long observedGeneration = 0;
        if (approval == null && resultCache != null) {
            String partition = authorityPartition(request.security());
            resultKey = tryBuildResultKey(partition, binding.authorizationFingerprint(), plan, context);
            if (resultKey != null) {
                resultHandle = ensureHandle(request, partition, plan, binding.authorizationFingerprint());
                var hit = resultCache.tryGetResult(resultKey);
                if (hit != null) return java.util.concurrent.CompletableFuture.completedFuture(
                        withCacheInfo(hit.result(), new ResultCacheInfo(resultHandle, true, hit.cachedAt(), Instant.now().plus(resultCacheTtl))));
                observedGeneration = resultCache.generation();
            }
        }
        final String cacheKeyForResult = resultKey;
        final String handleForResult = resultHandle;
        final long generationForResult = observedGeneration;
        var deadlineCts = context.createDeadlineCancellationSource(cancellationToken);
        return provider.executeAsync(providerPlan, context, deadlineCts.token())
                .whenComplete((ignored, error) -> {
                    if (error != null) {
                        String correlationId = correlationId(context);
                        auditLog.record(AuditEvent.createCorrelated(
                                AuditEvent.AuditCategory.READ_FAILED, "semantic_read",
                                request.security() == null ? null : request.security().subject(),
                                request.security() == null ? null : request.security().tenant(),
                                ExecutionEvidenceFactory.hash(error.getClass().getName()),
                                "Read provider execution failed", correlationId));
                    }
                })
                .thenApply(
                        result -> {
                            context.ensureWithinDeadline();
                            if (dispatchRevocationSnapshot != null) {
                                SecurityWarrantRevocationSnapshot finalSnapshot =
                                        validateWarrantRevocation(request.security(), Instant.now());
                                dispatchRevocationSnapshot.assertUnchanged(finalSnapshot);
                            }
                            Instant completedAt = Instant.now();
                            if (result.evidence() == null) {
                                auditLog.record(AuditEvent.createCorrelated(
                                        AuditEvent.AuditCategory.READ_SUCCEEDED, "semantic_read",
                                        request.security() == null ? null : request.security().subject(),
                                        request.security() == null ? null : request.security().tenant(),
                                        ExecutionEvidenceFactory.hash("completed-without-provider-evidence"),
                                        "Read provider completed without receipt evidence", correlationId(context)));
                                return storeResult(result, cacheKeyForResult, handleForResult, generationForResult);
                            }

                            String intentFingerprint;
                            try {
                                intentFingerprint =
                                        ExecutionEvidenceFactory.hash(
                                                "intent-v"
                                                        + versions.intentVersion()
                                                        + "|"
                                                        + intentFingerprintSource(request));
                            } catch (Exception e) {
                                throw new IllegalStateException(
                                        "Unable to serialize semantic request for intent"
                                                + " fingerprinting.",
                                        e);
                            }
                            String authorizationFingerprint = binding.authorizationFingerprint();
                            ExecutionEvidence baseEvidence = result.evidence();
                            ExecutionEvidence evidence =
                                    new ExecutionEvidence(
                                            baseEvidence.provider(),
                                            SemanticPlanFingerprint.create(plan),
                                            baseEvidence.authorizedNodeIds(),
                                            baseEvidence.rowsReturned(),
                                            baseEvidence.elapsedMilliseconds(),
                                            baseEvidence.providerOperationFingerprint(),
                                            intentFingerprint,
                                            authorizationFingerprint,
                                            baseEvidence.warrantId(),
                                            baseEvidence.warrantDigest(),
                                            baseEvidence.securityInvariantDigest(),
                                            baseEvidence.authorizationVersion());

                            List<String> effects =
                                    plan.root().operation()
                                                    == com.foundgine.core.semantic.planning
                                                            .ExecutionOperation.SCAN
                                            ? List.of("read")
                                            : List.of("read", "relationship-traversal");
                            List<Integer> affectedNodeIds =
                                    enumerateNodes(plan.root()).stream()
                                            .map(SemanticPlanNode::id)
                                            .toList();
                            String correlationId = correlationId(context);
                            ExecutionReceipt receipt =
                                    ExecutionReceiptFactory.create(
                                            UUID.randomUUID().toString().replace("-", ""),
                                            evidence,
                                            ExecutionReceiptFactory.fingerprintResult(result),
                                            affectedNodeIds,
                                            effects,
                                            startedAt,
                                            completedAt,
                                            versions.capabilityContractVersion(),
                                            versions.capabilityVersion(),
                                            versions.intentVersion(),
                                            versions.planVersion(),
                                            versions.semanticModelVersion(),
                                            approval != null ? approval.approvalId() : null,
                                            approval != null ? approval.approvedBy() : null,
                                            approval != null ? approval.approvedAt() : null,
                                            correlationId);

                            auditLog.record(AuditEvent.createCorrelated(
                                    AuditEvent.AuditCategory.READ_SUCCEEDED, "semantic_read",
                                    request.security() == null ? null : request.security().subject(),
                                    request.security() == null ? null : request.security().tenant(),
                                    receipt.resultFingerprint(), "Read execution completed; receipt=" + receipt.requestId(),
                                    correlationId));
                            return storeResult(new ExecutionResult(
                                    result.rows(), result.pageInfo(), evidence, receipt),
                                    cacheKeyForResult, handleForResult, generationForResult);
                        });
    }

    private ExecutionResult storeResult(ExecutionResult result, String key, String handle, long generation) {
        if (key == null || handle == null || resultCache == null || result.rows().size() > resultCacheMaxRows) return result;
        resultCache.trySetResult(key, result, resultCacheTtl, generation);
        return withCacheInfo(result, new ResultCacheInfo(handle, false, null, Instant.now().plus(resultCacheTtl)));
    }

    private static ExecutionResult withCacheInfo(ExecutionResult result, ResultCacheInfo info) {
        return new ExecutionResult(result.rows(), result.pageInfo(), result.evidence(), result.receipt(), info);
    }

    private String tryBuildResultKey(String partition, String authorizationFingerprint, SemanticPlan plan, ExecutionContext context) {
        try {
            String contextJson = CANONICAL_MAPPER.writeValueAsString(new TreeMap<>(context.effectiveValues()));
            return hashParts("result", cacheNamespace, partition, authorizationFingerprint,
                    SemanticPlanFingerprint.create(plan), contextJson);
        } catch (Exception unsupportedValue) { return null; }
    }

    private static List<SemanticPlanNode> enumerateNodes(SemanticPlanNode node) {
        List<SemanticPlanNode> result = new ArrayList<>();
        result.add(node);
        for (var child : node.children()) result.addAll(enumerateNodes(child));
        return result;
    }

    private static String correlationId(ExecutionContext context) {
        Object value = context == null ? null : context.effectiveValues().get(ExecutionContextKeys.CORRELATION_ID);
        if (value instanceof String text && text.matches("[A-Za-z0-9._:-]{1,128}")) return text;
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static ExecutionContext attachPaginationContext(
            SemanticPlan plan, ExecutionContext context) {
        var options = plan.root().queryOptions();
        if (options == null || (options.limit() == null && options.offset() == null))
            return context;

        Map<String, Object> values = new HashMap<>(context.effectiveValues());
        if (options.limit() != null)
            values.put(ExecutionContextKeys.PAGINATION_LIMIT, options.limit());
        if (options.offset() != null)
            values.put(ExecutionContextKeys.PAGINATION_OFFSET, options.offset());
        values.put(ExecutionContextKeys.PAGINATION_HAS_CURSOR, options.after() != null);

        return new ExecutionContext(values);
    }
}
