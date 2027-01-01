using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Capabilities;
using Foundgine.Core.Semantic.IR;
using Foundgine.Core.Semantic.Resolution;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Capabilities;
using Foundgine.Runtime.Diagnostics;
using Foundgine.Runtime.Security;
using Foundgine.Runtime.Security.Warrants;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Runtime;

/// <summary>
/// Application-facing facade over the Foundgine semantic execution pipeline.
/// Applications normally obtain this through dependency injection.
/// </summary>
public interface IProviderPlanCacheLifecycle
{
    /// <summary>Invalidates this engine's cache namespace. Stop routing and drain requests first.</summary>
    void InvalidateProviderPlanCache();
}

public sealed class FoundgineEngine : IFoundgine, IProviderPlanCacheLifecycle, IFoundgineResultHandles,
    IFoundgineExportExecutor
{
    private readonly SemanticModel _model;
    private readonly SemanticContractSnapshot _contract;
    private readonly ISemanticAuthorizationPolicy _authorizationPolicy;
    private readonly IPlanner _planner;
    private readonly IPlanOptimizer _planOptimizer;
    private readonly IProviderPlanCompiler _compiler;
    private readonly IExecutionProvider _provider;
    private readonly IProviderPlanCache _planCache;
    private readonly SemanticVersionSet _versions;
    private readonly SemanticCapabilityContract _securityContract;
    private readonly ISecurityWarrantKeyResolver? _warrantKeyResolver;
    private readonly string? _expectedWarrantIssuer;
    private readonly ISecurityWarrantReplayStore? _warrantReplayStore;
    private readonly ISecurityWarrantRevocationStore? _warrantRevocationStore;
    private readonly ISecurityWarrantDelegationTrustResolver? _warrantDelegationTrustResolver;
    private readonly SecurityResourceLimits _securityResourceLimits;
    private readonly IExecutionAuthorizationRevalidator _executionAuthorizationRevalidator;

    private readonly
        Func<SemanticAuthorizationEvidence, CancellationToken, ValueTask<ExecutionAuthorizationAuthorityState?>>?
        _executionAuthorizationAuthorityResolver;

    private readonly string _cacheNamespace;

    private readonly IResultCache? _resultCache;
    private readonly TimeSpan _resultCacheTtl = TimeSpan.FromSeconds(30);
    private readonly int _resultCacheMaxRows = 1000;

    // Process-local secret: handles are HMACs over authority partition + exact plan, so they are unguessable
    // and reveal nothing about schema or filter values.
    private readonly byte[] _handleSecret;

    private const string HandlePrefix = "fgr1.";
    private const string HandleDenied = "The result handle is invalid or has expired.";

    internal FoundgineEngine(
        FoundgineOptions options,
        SemanticContractSnapshot contract,
        IProviderPlanCompiler compiler,
        IExecutionProvider provider,
        SemanticModel? modelOverride = null,
        ISemanticAuthorizationPolicy? authorizationPolicyOverride = null)
    {
        ArgumentNullException.ThrowIfNull(options);
        _model = modelOverride ?? options.Model ?? throw new InvalidOperationException(
            "FoundgineOptions.Model must be configured.");
        _contract = contract ?? throw new ArgumentNullException(nameof(contract));
        _authorizationPolicy = authorizationPolicyOverride ?? options.AuthorizationPolicy ?? throw new InvalidOperationException(
            "FoundgineOptions.AuthorizationPolicy must be configured.");
        _planner = new Planner();
        _planOptimizer = new SemanticPlanOptimizer();
        _compiler = compiler ?? throw new ArgumentNullException(nameof(compiler));
        _provider = provider ?? throw new ArgumentNullException(nameof(provider));
        _planCache = options.PlanCache ?? new MemoryProviderPlanCache();
        _versions = SemanticVersionSet.For(_model);
        _securityContract = SemanticCapabilityContractDiscovery.Describe(_model, _authorizationPolicy);
        SecurityInvariantContractValidator.EnsureContractValid(_securityContract);
        _warrantKeyResolver = options.WarrantKeyResolver;
        _expectedWarrantIssuer = options.ExpectedWarrantIssuer;
        _warrantReplayStore = options.WarrantReplayStore;
        _warrantRevocationStore = options.WarrantRevocationStore;
        _warrantDelegationTrustResolver = options.WarrantDelegationTrustResolver;
        _securityResourceLimits = options.SecurityResourceLimits ?? new SecurityResourceLimits();
        _executionAuthorizationRevalidator = options.ExecutionAuthorizationRevalidator ??
                                             new SemanticExecutionAuthorizationRevalidator();
        _executionAuthorizationAuthorityResolver = options.ExecutionAuthorizationAuthorityResolver;
        _securityResourceLimits.Validate();
        _resultCache = options.ResultCache;
        _resultCacheTtl = options.ResultCacheTtl;
        _resultCacheMaxRows = options.ResultCacheMaxRows;
        if (options.ResultCacheNamespace is not null && string.IsNullOrWhiteSpace(options.ResultCacheNamespace))
            throw new ArgumentException("ResultCacheNamespace must not be blank.", nameof(options));
        var configuredNamespace = options.ResultCacheNamespace ?? Guid.NewGuid().ToString("N");
        var configuredSecret = options.ResultCacheHandleSecret?.ToArray() ?? RandomNumberGenerator.GetBytes(32);
        if (configuredSecret.Length < 32)
            throw new ArgumentException("ResultCacheHandleSecret must contain at least 32 random bytes.", nameof(options));
        // A named runtime gets a deterministic integrity partition even when the host shares
        // a distributed result cache and portable-handle key across replicas.
        if (modelOverride is not null)
        {
            var partition = _versions.SemanticModelVersion;
            _cacheNamespace = $"{configuredNamespace}:{partition}";
            _handleSecret = HMACSHA256.HashData(configuredSecret, Encoding.UTF8.GetBytes(partition));
        }
        else
        {
            _cacheNamespace = configuredNamespace;
            _handleSecret = configuredSecret;
        }
    }

    /// <summary>
    /// Convenience overload for callers (largely tests) that build
    /// <see cref="FoundgineOptions"/> directly and do not already hold a
    /// frozen <see cref="SemanticContractSnapshot"/>. The snapshot is derived
    /// from <see cref="FoundgineOptions.Model"/> the same way
    /// <see cref="FoundgineServiceCollectionExtensions"/> does at startup.
    /// </summary>
    internal FoundgineEngine(
        FoundgineOptions options,
        IProviderPlanCompiler compiler,
        IExecutionProvider provider)
        : this(options, CreateContract(options), compiler, provider)
    {
    }

    private static SemanticContractSnapshot CreateContract(FoundgineOptions options)
    {
        ArgumentNullException.ThrowIfNull(options);
        var model = options.Model ?? throw new InvalidOperationException(
            "FoundgineOptions.Model must be configured.");
        return model.Freeze().CreateSnapshot();
    }

    /// <summary>
    /// Internal-compatible constructor for adapters/tests that intentionally
    /// provide the orchestration components themselves.
    /// </summary>
    internal FoundgineEngine(
        SemanticModel model,
        ISemanticAuthorizationPolicy authorizationPolicy,
        IPlanner planner,
        IProviderPlanCompiler compiler,
        IExecutionProvider provider,
        IProviderPlanCache? planCache = null)
    {
        _model = model ?? throw new ArgumentNullException(nameof(model));
        _contract = _model.Freeze().CreateSnapshot();
        _authorizationPolicy = authorizationPolicy ?? throw new ArgumentNullException(nameof(authorizationPolicy));
        _planner = planner ?? throw new ArgumentNullException(nameof(planner));
        _planOptimizer = new SemanticPlanOptimizer();
        _compiler = compiler ?? throw new ArgumentNullException(nameof(compiler));
        _provider = provider ?? throw new ArgumentNullException(nameof(provider));
        _planCache = planCache ?? new MemoryProviderPlanCache();
        _cacheNamespace = Guid.NewGuid().ToString("N");
        _handleSecret = RandomNumberGenerator.GetBytes(32);
        _versions = SemanticVersionSet.For(_model);
        _securityContract = SemanticCapabilityContractDiscovery.Describe(_model, _authorizationPolicy);
        SecurityInvariantContractValidator.EnsureContractValid(_securityContract);
        _securityResourceLimits = new SecurityResourceLimits();
        _executionAuthorizationRevalidator = new SemanticExecutionAuthorizationRevalidator();
    }

    public SemanticAuthorizationCapabilities DescribeCapabilities() =>
        SemanticAuthorizationCapabilityDiscovery.Describe(_model, _authorizationPolicy);

    public SemanticCapabilityContract DescribeCapabilityContract() =>
        SemanticCapabilityContractDiscovery.Describe(_model, _authorizationPolicy);

    public SemanticCapabilityContract DescribeCapabilityContract(SecurityExecutionContext security)
    {
        ArgumentNullException.ThrowIfNull(security);
        ValidateDiscoveryWarrant(security);

        var contract = SemanticCapabilityContractDiscovery.Describe(_model, _authorizationPolicy);
        var visible = contract.Capabilities
            .Where(capability => SecurityWarrantAuthorization.Allows(
                security.Warrant,
                security.Subject,
                security.Audience,
                capability.Id,
                capability.Operation,
                security.Tenant,
                security.ResourceScope))
            .ToArray();

        return contract with { Capabilities = visible };
    }

    private void ValidateDiscoveryWarrant(SecurityExecutionContext security)
    {
        if (_warrantKeyResolver is null)
            throw new InvalidOperationException(
                "Warrant-backed capability discovery requires a warrant key resolver.");

        VerifyWarrantTrust(security, DateTimeOffset.UtcNow);
        ValidateWarrantRevocation(security, DateTimeOffset.UtcNow);
    }

    /// <summary>
    /// Permanently invalidates this engine generation's provider-plan cache entries.
    /// The host must stop routing new requests and drain in-flight requests before calling.
    /// Warrant replay, revocation and signing-key state are not affected.
    /// </summary>
    public void InvalidateProviderPlanCache()
    {
        if (_planCache is not INamespacedProviderPlanCache namespacedCache)
            throw new NotSupportedException(
                "The configured provider-plan cache does not support namespace invalidation.");

        namespacedCache.RemoveNamespace(_cacheNamespace);
    }

    public SemanticVersionSet DescribeVersionSet() => _versions;

    public DryRunResult DryRun(
        SemanticRequest request) =>
        DryRunCore(request, export: false);

    private DryRunResult DryRunCore(SemanticRequest request, bool export)
    {
        ArgumentNullException.ThrowIfNull(request);
        SecurityResourceLimitValidator.Validate(request, _securityResourceLimits);

        AuthenticateBeforeDiscovery(request);
        var graph = new SemanticRequestResolver(_contract).Resolve(request);
        var semanticOperation = SemanticOperationCompiler.Compile(graph);
        ValidateWarrant(request, semanticOperation, consumeReplay: false);
        var policy = export ? ExportPolicy(request, semanticOperation) : _authorizationPolicy;
        var authorization =
            new SemanticAuthorizer(policy).AuthorizeWithEvidence(_contract, semanticOperation);
        if (export) EnsureNothingDropped(semanticOperation.Root, authorization.Operation.Root);
        authorization.EnsureMatches(_contract);
        var authorizedOperation = authorization.Operation;
        var plan = BuildSecuredPlan(authorization);
        return new DryRunResult(PlanInspector.Inspect(plan));
    }

    public PlanApproval ApprovePlan(SemanticRequest request, string approvedBy) =>
        ApprovePlanCore(request, approvedBy, export: false);

    /// <inheritdoc />
    public PlanApproval ApproveExportPlan(SemanticRequest request, string approvedBy) =>
        ApprovePlanCore(request, approvedBy, export: true);

    private PlanApproval ApprovePlanCore(SemanticRequest request, string approvedBy, bool export)
    {
        ArgumentNullException.ThrowIfNull(request);
        ArgumentException.ThrowIfNullOrWhiteSpace(approvedBy);

        var dryRun = DryRunCore(request, export);
        return new PlanApproval(
            request,
            Guid.NewGuid().ToString("N"),
            dryRun.Inspection.PlanFingerprint,
            _versions.SemanticModelVersion,
            _versions.CapabilityContractVersion,
            _versions.CapabilityVersion,
            _versions.IntentVersion,
            _versions.PlanVersion,
            approvedBy,
            DateTimeOffset.UtcNow);
    }

    public Task<ExecutionResult> ExecuteApprovedAsync(
        PlanApproval approval,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default) =>
        FoundgineRuntimeDiagnostics.Observe(
            FoundgineRuntimeDiagnostics.Operations.ReadApproved,
            () => ExecuteApprovedCoreAsync(approval, context, cancellationToken, export: false));

    /// <inheritdoc />
    public Task<ExecutionResult> ExecuteApprovedExportAsync(
        PlanApproval approval,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default) =>
        FoundgineRuntimeDiagnostics.Observe(
            FoundgineRuntimeDiagnostics.Operations.ReadApproved,
            () => ExecuteApprovedCoreAsync(approval, context, cancellationToken, export: true));

    private Task<ExecutionResult> ExecuteApprovedCoreAsync(
        PlanApproval approval,
        ExecutionContext? context,
        CancellationToken cancellationToken,
        bool export)
    {
        ArgumentNullException.ThrowIfNull(approval);
        SecurityResourceLimitValidator.Validate(approval.Request, _securityResourceLimits);

        if (!string.Equals(approval.SemanticModelVersion, _versions.SemanticModelVersion, StringComparison.Ordinal) ||
            approval.CapabilityContractVersion != _versions.CapabilityContractVersion ||
            approval.CapabilityVersion != _versions.CapabilityVersion ||
            approval.IntentVersion != _versions.IntentVersion ||
            approval.PlanVersion != _versions.PlanVersion)
        {
            throw new InvalidOperationException(
                "The approval was created against an incompatible semantic version set. Re-run dry-run and obtain a new approval.");
        }

        AuthenticateBeforeDiscovery(approval.Request);
        var graph = new SemanticRequestResolver(_contract).Resolve(approval.Request);
        var semanticOperation = SemanticOperationCompiler.Compile(graph);
        // Export checks run before the warrant nonce is consumed, so a refusal does not use it up.
        var policy = export ? ExportPolicy(approval.Request, semanticOperation) : _authorizationPolicy;
        ValidateWarrant(approval.Request, semanticOperation, consumeReplay: true);
        var authorization =
            new SemanticAuthorizer(policy).AuthorizeWithEvidence(_contract, semanticOperation);
        if (export) EnsureNothingDropped(semanticOperation.Root, authorization.Operation.Root);
        authorization.EnsureMatches(_contract);
        var authorizedOperation = authorization.Operation;
        var plan = BuildSecuredPlan(authorization);
        var currentFingerprint = SemanticPlanFingerprint.Create(plan);

        if (!string.Equals(currentFingerprint, approval.PlanFingerprint, StringComparison.Ordinal))
        {
            throw new InvalidOperationException(
                "The approved plan no longer matches the current authorized plan. Re-run dry-run and obtain a new approval.");
        }

        var executionIr = ExecutionIRCompiler.Compile(plan);
        var cacheKey = BuildProviderPlanCacheKey(plan, approval.Request.Security);
        var providerPlan = _planCache.GetOrAdd(
            cacheKey,
            () => SecurityInvariantProofGate.AttachAndValidate(
                _compiler.Compile(executionIr), executionIr, _compiler));

        var executionContext = AttachPaginationContext(plan, context ?? new ExecutionContext());
        return ExecuteAndEnrichEvidenceAsync(
            approval.Request,
            plan,
            providerPlan,
            executionContext,
            executionIr,
            cancellationToken,
            approval,
            authorization.Evidence);
    }

    public Task<ExecutionResult> ExecuteAsync(
        Foundgine.Core.Semantic.Intent.ReadIntent intent,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(intent);
        AuthenticateBeforeDiscovery(intent.Security);
        var request = new Foundgine.Core.Semantic.Intent.ReadIntentCompiler(_model).Compile(intent);
        return ExecuteAsync(request, context, cancellationToken);
    }

    public Task<ExecutionResult> ExecuteAsync(
        SemanticRequest request,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default) =>
        FoundgineRuntimeDiagnostics.Observe(
            FoundgineRuntimeDiagnostics.Operations.Read,
            () => ExecuteCoreAsync(request, context, cancellationToken));

    /// <inheritdoc />
    public Task<ExecutionResult> ExecuteByHandleAsync(
        string handle,
        SecurityExecutionContext? security,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(handle);
        if (_resultCache is null)
            throw new NotSupportedException("Result handles require FoundgineOptions.ResultCache to be configured.");

        // Authenticate first so an unauthenticated caller learns nothing about which handles exist.
        AuthenticateBeforeDiscovery(security);

        if (!_resultCache.TryGetHandle(handle, out var stored) ||
            !CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(stored.Partition),
                Encoding.UTF8.GetBytes(AuthorityPartitionOf(security))))
            throw new UnauthorizedAccessException(HandleDenied);

        // The stored request never carries a warrant. The caller's freshly verified context is attached and the
        // full pipeline re-authorizes it exactly like a first-time read.
        return FoundgineRuntimeDiagnostics.Observe(
            FoundgineRuntimeDiagnostics.Operations.ReadByHandle,
            () => ExecuteCoreAsync(stored.Request with { Security = security }, context, cancellationToken));
    }

    private Task<ExecutionResult> ExecuteCoreAsync(
        SemanticRequest request,
        ExecutionContext? context,
        CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(request);
        SecurityResourceLimitValidator.Validate(request, _securityResourceLimits);

        AuthenticateBeforeDiscovery(request);
        var graph = new SemanticRequestResolver(_contract).Resolve(request);
        var semanticOperation = SemanticOperationCompiler.Compile(graph);
        ValidateWarrant(request, semanticOperation, consumeReplay: true);
        var authorization =
            new SemanticAuthorizer(_authorizationPolicy).AuthorizeWithEvidence(_contract, semanticOperation);
        authorization.EnsureMatches(_contract);
        var authorizedOperation = authorization.Operation;
        var plan = BuildSecuredPlan(authorization);
        var executionIr = ExecutionIRCompiler.Compile(plan);
        var cacheKey = BuildProviderPlanCacheKey(plan, request.Security);
        var providerPlan = _planCache.GetOrAdd(
            cacheKey,
            () => SecurityInvariantProofGate.AttachAndValidate(
                _compiler.Compile(executionIr), executionIr, _compiler));

        var executionContext = AttachPaginationContext(plan, context ?? new ExecutionContext());

        return ExecuteAndEnrichEvidenceAsync(
            request,
            plan,
            providerPlan,
            executionContext,
            executionIr,
            cancellationToken,
            authorizationEvidence: authorization.Evidence,
            allowResultCache: true);
    }

    private string BuildProviderPlanCacheKey(
        SemanticPlan plan,
        SecurityExecutionContext? security)
    {
        // Paging values are part of the key: a compiled plan holds its page size and cursor, and is bound to
        // the Execution IR it was compiled from. The shape key, which leaves them out, is not enough here.
        var shape = SemanticPlanFingerprint.Create(plan);

        // Security-bearing requests are partitioned by the exact warrant digest.
        // The compiled provider plan may be semantically identical across callers,
        // but an authority-bearing cache entry must never become an authority
        // confused cache artifact. This is deliberately conservative: warrant
        // changes create a new cache partition rather than relying on inferred
        // equivalence of grants/constraints.
        return security is null
            ? _cacheNamespace + ":" + shape
            : _cacheNamespace + ":authority:" + security.AuthorityCachePartition + ":" + shape;
    }

    /// <summary>
    /// Tenant-first gate. Runs before the request is resolved against the
    /// semantic model, so an unauthenticated or wrong-tenant caller can never
    /// use resolver errors to probe entity, field or relationship names.
    /// Denials are deliberately generic and carry no schema detail.
    /// </summary>
    private void AuthenticateBeforeDiscovery(SemanticRequest request) =>
        AuthenticateBeforeDiscovery(request.Security);

    private void AuthenticateBeforeDiscovery(SecurityExecutionContext? security)
    {
        if (security is null)
            return;

        ValidateDiscoveryWarrant(security);

        var warrant = security.Warrant;
        var tenants = warrant.Constraints.AllowedTenants;
        if (!StringComparer.Ordinal.Equals(warrant.Subject, security.Subject) ||
            (tenants.Count > 0 &&
             (security.Tenant is null || !tenants.Contains(security.Tenant, StringComparer.Ordinal))))
            throw new UnauthorizedAccessException(
                "The warrant does not authorize the requested subject or tenant scope.");
    }

    private void VerifyWarrantTrust(SecurityExecutionContext security, DateTimeOffset now)
    {
        var warrant = security.Warrant;
        var isDelegated = warrant.ParentId is not null || warrant.ParentDigest is not null ||
                          warrant.DelegationPath.Count != 0;

        if (isDelegated || security.DelegationChain is not null)
        {
            if (string.IsNullOrWhiteSpace(_expectedWarrantIssuer))
                throw new InvalidOperationException(
                    "Delegated warrant execution requires an explicitly configured root issuer.");

            SecurityWarrantExecutionTrust.Verify(
                warrant,
                _warrantKeyResolver!,
                _expectedWarrantIssuer,
                security.Audience,
                now,
                security.DelegationChain,
                _warrantDelegationTrustResolver,
                security.Tenant);
            return;
        }

        SecurityWarrantVerifier.Verify(
            warrant, _warrantKeyResolver!, now, _expectedWarrantIssuer, security.Audience);
    }

    private SecurityWarrantRevocationSnapshot ValidateWarrantRevocation(SecurityExecutionContext security, DateTimeOffset now)
    {
        if (_warrantRevocationStore is null)
            throw new InvalidOperationException(
                "Warrant-backed discovery and execution require a warrant revocation store; refusing to run without current revocation state.");

        return SecurityWarrantRevocationGuard.Validate(
            security.Warrant, _warrantRevocationStore, now);
    }

    private void ValidateWarrant(SemanticRequest request, SemanticOperation operation, bool consumeReplay)
    {
        var security = request.Security;
        if (security is null)
            return;

        if (_warrantKeyResolver is null)
            throw new InvalidOperationException(
                "A security warrant was supplied, but no warrant key resolver is configured.");

        VerifyWarrantTrust(security, DateTimeOffset.UtcNow);
        ValidateWarrantRevocation(security, DateTimeOffset.UtcNow);

        var capabilities = operation.Root.TraverseDepthFirst()
            .Select(node => _securityContract.Capabilities.FirstOrDefault(c =>
                c.TargetEntityId == node.EntityId &&
                string.Equals(c.Operation, "read", StringComparison.Ordinal)))
            .Where(c => c is not null)
            .Cast<SemanticCapability>()
            .DistinctBy(c => c.Id, StringComparer.Ordinal)
            .ToArray();

        if (capabilities.Length == 0)
            throw new InvalidOperationException(
                $"No security capability contract exists for root entity '{operation.Root.EntityId}' and its semantic composition.");

        var requestedFields = operation.Root.TraverseDepthFirst()
            .SelectMany(node => node.Fields
                .Select(fieldId => _model.TryGet(node.EntityId, out var entity)
                    ? entity.Fields.FirstOrDefault(f => f.Id == fieldId)?.Name
                    : null))
            .Where(name => name is not null)
            .Cast<string>()
            .ToArray();

        var composition = SecurityCapabilityComposition.Validate(
            capabilities,
            security.Warrant,
            security.Subject,
            security.Audience,
            security.Tenant,
            security.ResourceScope,
            requestedFields,
            request.Options?.Limit);

        if (!composition.IsSatisfied)
            throw new UnauthorizedAccessException(composition.FailureReason);

        if (consumeReplay)
        {
            if (_warrantReplayStore is null)
                throw new InvalidOperationException(
                    "Executing a warrant-backed request requires a warrant replay store.");
            SecurityWarrantReplayGuard.Consume(
                security.Warrant,
                _warrantReplayStore,
                DateTimeOffset.UtcNow);
        }
    }

    private ISemanticAuthorizationPolicy ExportPolicy(SemanticRequest request, SemanticOperation operation)
    {
        if (_authorizationPolicy is not IExplicitNamedOperationPolicy explicitPolicy)
            throw new UnauthorizedAccessException(
                "Export requires an authorization policy that grants named operations explicitly.");

        if (request.Security is { } security)
        {
            // A warrant delegating read only (for example to an agent) does not delegate export.
            foreach (var node in operation.Root.TraverseDepthFirst())
            {
                if (!_model.TryGet(node.EntityId, out var entity) ||
                    !SecurityWarrantAuthorization.Allows(security.Warrant, security.Subject, security.Audience,
                        entity.Name + ".Export", "export", security.Tenant, security.ResourceScope))
                    throw new UnauthorizedAccessException("The warrant does not grant export.");
            }
        }

        return new ExportAuthorizationPolicy(explicitPolicy, _model);
    }

    /// <summary>
    /// Ordinary reads leave out what the caller may not see. An export is refused instead, so that an approver never
    /// signs off a request that differs from what would be exported.
    /// </summary>
    private static void EnsureNothingDropped(SemanticReadNode requested, SemanticReadNode authorized)
    {
        if (requested.Fields.Distinct().Except(authorized.Fields).Any() ||
            requested.Children.Count != authorized.Children.Count)
            throw new UnauthorizedAccessException("Export refused: part of the request is not permitted.");
        for (var i = 0; i < requested.Children.Count; i++)
            EnsureNothingDropped(requested.Children[i], authorized.Children[i]);
    }

    private SemanticPlan BuildSecuredPlan(SemanticAuthorizationResult authorization)
    {
        ArgumentNullException.ThrowIfNull(authorization);
        authorization.EnsureMatches(_contract);

        var planned = _planner.Plan(_contract, authorization);
        var optimized = _planOptimizer.Optimize(planned);
        if (!optimized.SecurityProof.IsSatisfied)
            throw new InvalidOperationException(
                "The optimized semantic plan does not carry a satisfied security-preservation proof.");

        var capability = _securityContract.Capabilities.FirstOrDefault(c =>
            c.TargetEntityId == authorization.Operation.Root.EntityId &&
            string.Equals(c.Operation, "read", StringComparison.Ordinal));

        if (capability is null)
            throw new InvalidOperationException(
                $"No security capability contract exists for root entity '{authorization.Operation.Root.EntityId}' and operation 'read'.");

        var plan = SecurityInvariantPlanRequirements.Attach(
            optimized.Plan,
            capability.EffectiveSecurityInvariants);
        if (plan.EffectiveSecurityInvariants.Count == 0)
            throw new InvalidOperationException(
                "The semantic execution contract is empty; no executable plan may be produced.");

        foreach (var id in plan.EffectiveSecurityInvariants)
            if (!SecurityInvariantRegistry.Contains(id))
                throw new InvalidOperationException(
                    $"The semantic plan contains unknown security invariant '{id}'.");

        return plan;
    }

    private async Task<ExecutionResult> ExecuteAndEnrichEvidenceAsync(
        SemanticRequest request,
        SemanticPlan plan,
        ProviderPlan providerPlan,
        ExecutionContext context,
        ExecutionIR executionIr,
        CancellationToken cancellationToken,
        PlanApproval? approval = null,
        SemanticAuthorizationEvidence? authorizationEvidence = null,
        bool allowResultCache = false)
    {
        SecurityInvariantExecutionGate.EnsureExecutable(providerPlan, executionIr);

        if (authorizationEvidence is null)
            throw new InvalidOperationException(
                "Executable semantic plans require authorization evidence bound to the same semantic contract.");

        var binding = plan.AuthorizationBinding
                      ?? throw new InvalidOperationException(
                          "Executable semantic plans require an authorization binding.");
        binding.EnsureMatches(_contract, authorizationEvidence);

        // Final authorization check immediately before provider execution. This is
        // intentionally after cache lookup and provider-plan construction so a
        // previously valid artifact cannot bypass the current authority state.
        var currentAuthority = _executionAuthorizationAuthorityResolver is null
            ? null
            : await _executionAuthorizationAuthorityResolver(authorizationEvidence, cancellationToken);
        if (_executionAuthorizationAuthorityResolver is not null && currentAuthority is null)
            throw new InvalidOperationException(
                "The configured execution authorization authority resolver returned no current authority state; " +
                "execution fails closed before provider dispatch.");
        await _executionAuthorizationRevalidator.ValidateAsync(
            _contract, authorizationEvidence, currentAuthority, cancellationToken);

        ExecutionIRBoundary.EnsureProviderPlan(_contract, executionIr, providerPlan, authorizationEvidence);

        context.EnsureWithinDeadline();
        var startedAt = DateTimeOffset.UtcNow;
        SecurityWarrantRevocationSnapshot? revocationSnapshot = null;
        if (request.Security is { } security)
        {
            // Revalidate signatures, delegation edges, expiry and revocation immediately before dispatch.
            VerifyWarrantTrust(security, startedAt);
            // One validation both enforces revocation (and throws when no store is configured) and captures the snapshot.
            revocationSnapshot = ValidateWarrantRevocation(security, startedAt);
        }

        // Result cache: consulted only here, after authentication, warrant trust and revocation, resolution,
        // authorization, execution-time revalidation and plan-cache lookup have all passed for this caller.
        string? resultKey = null;
        string? handle = null;
        long observedGeneration = 0;
        if (allowResultCache && _resultCache is not null)
        {
            var partition = AuthorityPartitionOf(request.Security);
            resultKey = TryBuildResultKey(partition, binding.AuthorizationFingerprint, plan, context);
            if (resultKey is not null)
            {
                handle = EnsureHandle(request, partition, plan, binding.AuthorizationFingerprint);
                if (_resultCache.TryGetResult(resultKey, out var hit))
                    return hit.Result with
                    {
                        Cache = new ResultCacheInfo(handle, true, hit.CachedAt, HandleExpiry())
                    };
                observedGeneration = _resultCache.Generation;
            }
        }

        using var deadlineCts = context.CreateDeadlineCancellationSource(cancellationToken);
        var result = await _provider.ExecuteAsync(providerPlan, context, deadlineCts.Token);
        context.EnsureWithinDeadline();
        if (revocationSnapshot is { } snapshot)
        {
            // One bracketed validation re-checks revocation and yields the current sequence to compare.
            var finalSnapshot = SecurityWarrantRevocationGuard.Validate(
                request.Security!.Warrant, _warrantRevocationStore!, DateTimeOffset.UtcNow);
            snapshot.AssertUnchanged(finalSnapshot);
        }
        var completedAt = DateTimeOffset.UtcNow;
        if (result.Evidence is null)
            return StoreResult(result, resultKey, handle, observedGeneration);

        var intentFingerprint = ExecutionEvidenceFactory.Hash(
            $"intent-v{_versions.IntentVersion}|{JsonSerializer.Serialize(request)}");
        var authorizationFingerprint = binding.AuthorizationFingerprint;
        var evidence = result.Evidence with
        {
            PlanFingerprint = SemanticPlanFingerprint.Create(plan),
            IntentFingerprint = intentFingerprint,
            AuthorizationFingerprint = authorizationFingerprint
        };

        var effects = plan.Root.Operation == ExecutionOperation.Scan
            ? new[] { "read" }
            : new[] { "read", "relationship-traversal" };
        var affectedNodeIds = EnumerateNodes(plan.Root).Select(node => node.Id);
        var receipt = ExecutionReceiptFactory.Create(
            requestId: Guid.NewGuid().ToString("N"),
            evidence,
            ExecutionReceiptFactory.FingerprintResult(result),
            affectedNodeIds,
            effects,
            startedAt,
            completedAt,
            _versions.CapabilityContractVersion,
            _versions.CapabilityVersion,
            _versions.IntentVersion,
            _versions.PlanVersion,
            _versions.SemanticModelVersion,
            approval?.ApprovalId,
            approval?.ApprovedBy,
            approval?.ApprovedAt);

        return StoreResult(
            result with { Evidence = evidence, Receipt = receipt },
            resultKey, handle, observedGeneration);
    }

    private ExecutionResult StoreResult(ExecutionResult result, string? resultKey, string? handle, long observedGeneration)
    {
        if (resultKey is null || handle is null || _resultCache is null ||
            result.Rows.Count > _resultCacheMaxRows)
            return result;

        _resultCache.TrySetResult(resultKey, result, _resultCacheTtl, observedGeneration);
        return result with { Cache = new ResultCacheInfo(handle, false, null, HandleExpiry()) };
    }

    private DateTimeOffset HandleExpiry() => DateTimeOffset.UtcNow + _resultCacheTtl;

    /// <summary>Digest of who is asking: subject, audience, tenant, resource scope. Never the single-use warrant itself.</summary>
    private static string AuthorityPartitionOf(SecurityExecutionContext? security) =>
        security is null
            ? "anonymous"
            : HashParts("authority", security.Subject, security.Audience, security.Tenant ?? "-",
                security.ResourceScope ?? "-");

    private string? TryBuildResultKey(
        string partition, string authorizationFingerprint, SemanticPlan plan, ExecutionContext context)
    {
        // Runtime context values can drive authorization predicates, so they are part of the key. A value that
        // cannot be serialized makes the request uncacheable rather than risking a shared key.
        string contextDigest;
        try
        {
            var builder = new StringBuilder();
            foreach (var pair in context.EffectiveValues.OrderBy(p => p.Key, StringComparer.Ordinal))
                builder.Append(pair.Key.Length).Append(':').Append(pair.Key).Append('=')
                    .Append(JsonSerializer.Serialize(pair.Value)).Append(';');
            contextDigest = builder.ToString();
        }
        catch (Exception)
        {
            return null;
        }

        return HashParts("result", _cacheNamespace, partition, authorizationFingerprint,
            SemanticPlanFingerprint.Create(plan), contextDigest);
    }

    private string EnsureHandle(SemanticRequest request, string partition, SemanticPlan plan, string authorizationFingerprint)
    {
        var mac = HMACSHA256.HashData(
            _handleSecret,
            Encoding.UTF8.GetBytes(HashParts(partition, authorizationFingerprint, SemanticPlanFingerprint.Create(plan))));
        var token = HandlePrefix + Base64UrlEncode(mac.AsSpan(0, 16));

        if (!_resultCache!.TryGetHandle(token, out _))
            _resultCache.SetHandle(
                token,
                new ResultHandle(request with { Security = null }, partition, DateTimeOffset.MinValue),
                _resultCacheTtl);
        return token;
    }

    private static string Base64UrlEncode(ReadOnlySpan<byte> bytes) =>
        Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    /// <summary>Length-prefixed SHA-256 so field boundaries cannot be forged by field content.</summary>
    private static string HashParts(params string[] parts)
    {
        var builder = new StringBuilder();
        foreach (var part in parts)
            builder.Append(part.Length).Append(':').Append(part).Append('|');
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(builder.ToString())));
    }

    private static IEnumerable<SemanticPlanNode> EnumerateNodes(SemanticPlanNode node)
    {
        yield return node;
        foreach (var child in node.Children)
        foreach (var descendant in EnumerateNodes(child))
            yield return descendant;
    }

    private static ExecutionContext AttachPaginationContext(SemanticPlan plan, ExecutionContext context)
    {
        var options = plan.Root.QueryOptions;
        if (options?.Limit is null && options?.Offset is null)
            return context;

        var values = new Dictionary<string, object?>(context.EffectiveValues, StringComparer.Ordinal);
        if (options.Limit is { } limit)
            values[ExecutionContextKeys.PaginationLimit] = limit;
        if (options.Offset is { } offset)
            values[ExecutionContextKeys.PaginationOffset] = offset;
        values[ExecutionContextKeys.PaginationHasCursor] = options.After is not null;

        return new ExecutionContext(values);
    }
}
