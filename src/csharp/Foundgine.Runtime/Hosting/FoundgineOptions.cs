using Foundgine.Core.Semantic;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Core.Semantic.Security.Execution;
using Microsoft.Extensions.DependencyInjection;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Semantics;

namespace Foundgine.Runtime;

/// <summary>
/// Application-level Foundgine configuration. Provider-specific services
/// remain outside this object and are registered by the provider adapter.
/// </summary>
public sealed class FoundgineOptions
{
    /// <summary>
    /// Optional structural metadata source. When supplied, Foundgine discovers
    /// the ordinary semantic model from metadata before applying semantic
    /// configuration.
    /// </summary>
    public IMetadataCatalog? Metadata { get; private set; }

    /// <summary>Optional semantic enrichment applied after structural discovery.</summary>
    public Action<SemanticModelBuilder>? SemanticConfiguration { get; private set; }

    /// <summary>Optional application authorization configuration.</summary>
    public SemanticAuthorizationConfiguration? AuthorizationConfiguration { get; private set; }

    /// <summary>Execution identity consumed by configured authorization rules.</summary>
    public SemanticAuthorizationContext AuthorizationContext { get; private set; } = new();

    public SemanticModel? Model { get; set; }

    private readonly List<(string Label, SemanticModel Model)> _models = [];
    private string? _defaultModelLabel;
    private readonly Dictionary<string, ISemanticAuthorizationPolicy> _modelAuthorizationPolicies = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, (IMutationSchema Schema, Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider Provider)> _modelMutationConfigurations = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>Registers a named immutable semantic model. Labels are independent of contract fingerprints.</summary>
    public FoundgineOptions AddModel(string label, SemanticModel model, bool isDefault = false)
    {
        label = ModelVersionLabel.Normalize(label, nameof(label));
        ArgumentNullException.ThrowIfNull(model);
        if (_models.Any(x => string.Equals(x.Label, label, StringComparison.OrdinalIgnoreCase)))
            throw new InvalidOperationException($"Semantic model label '{label}' is already registered.");
        _models.Add((label, model));
        if (isDefault)
        {
            if (_defaultModelLabel is not null)
                throw new InvalidOperationException("Only one semantic model can be the default.");
            _defaultModelLabel = label;
        }
        return this;
    }

    /// <summary>Registers a model with an authorization policy isolated to that version.</summary>
    public FoundgineOptions AddModel(string label, SemanticModel model, ISemanticAuthorizationPolicy authorizationPolicy, bool isDefault = false)
    {
        ArgumentNullException.ThrowIfNull(authorizationPolicy);
        AddModel(label, model, isDefault);
        _modelAuthorizationPolicies.Add(ModelVersionLabel.Normalize(label, nameof(label)), authorizationPolicy);
        return this;
    }

    /// <summary>Registers mutation schema and execution provider exclusively for one model version.</summary>
    public FoundgineOptions ConfigureModelMutations(
        string label,
        IMutationSchema schema,
        Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider provider)
    {
        label = ModelVersionLabel.Normalize(label, nameof(label));
        ArgumentNullException.ThrowIfNull(schema);
        ArgumentNullException.ThrowIfNull(provider);
        if (!_models.Any(x => string.Equals(x.Label, label, StringComparison.OrdinalIgnoreCase)))
            throw new InvalidOperationException($"Cannot configure mutations for unregistered semantic model '{label}'.");
        if (!_modelMutationConfigurations.TryAdd(label, (schema, provider)))
            throw new InvalidOperationException($"Mutation configuration for semantic model '{label}' is already registered.");
        return this;
    }

    internal FoundgineModelCatalog? BuildModelCatalog()
    {
        if (_models.Count == 0) return null;
        var defaultLabel = _defaultModelLabel ?? (_models.Count == 1 ? _models[0].Label : null);
        if (defaultLabel is null)
            throw new InvalidOperationException("Multiple semantic models are registered; mark exactly one with isDefault: true.");
        return new FoundgineModelCatalog(_models, defaultLabel, _modelAuthorizationPolicies, _modelMutationConfigurations);
    }

    public ISemanticAuthorizationPolicy? AuthorizationPolicy { get; set; }

    public FoundgineOptions UseMetadata(IMetadataCatalog metadata)
    {
        Metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        return this;
    }

    public FoundgineOptions ConfigureSemantics(Action<SemanticModelBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(configure);
        SemanticConfiguration = SemanticConfiguration is null
            ? configure
            : Compose(SemanticConfiguration, configure);
        return this;
    }

    public FoundgineOptions ConfigureAuthorization(
        Action<SemanticAuthorizationConfiguration> configure,
        SemanticAuthorizationContext? context = null)
    {
        ArgumentNullException.ThrowIfNull(configure);
        AuthorizationConfiguration ??= new SemanticAuthorizationConfiguration();
        configure(AuthorizationConfiguration);
        if (context is not null)
            AuthorizationContext = context;
        return this;
    }

    private static Action<SemanticModelBuilder> Compose(
        Action<SemanticModelBuilder> first,
        Action<SemanticModelBuilder> second) => builder =>
    {
        first(builder);
        second(builder);
    };

    /// <summary>
    /// Optional cache for compiled provider plans. Authorization is always evaluated
    /// before a cache lookup, and authorization predicates remain part of the cached plan.
    /// </summary>
    public IProviderPlanCache? PlanCache { get; set; }

    /// <summary>
    /// Optional, off by default. When set, authorized result rows may be reused for <see cref="ResultCacheTtl"/> and
    /// reads return an opaque handle (<c>ExecutionResult.Cache.Handle</c>) usable with
    /// <see cref="IFoundgineResultHandles"/>. Authentication, warrant verification, revocation, resolution and
    /// authorization still run on every request; only the provider round trip is skipped. Entries are invalidated by
    /// mutations committed through this host's mutation engine; writes made elsewhere stay visible until the TTL
    /// expires. The default store is process-local.
    /// </summary>
    public IResultCache? ResultCache { get; set; }

    /// <summary>Maximum age of cached rows and handles. Keep it short; it bounds staleness from external writes.</summary>
    public TimeSpan ResultCacheTtl { get; set; } = TimeSpan.FromSeconds(30);

    /// <summary>Results with more rows than this are never cached.</summary>
    public int ResultCacheMaxRows { get; set; } = 1000;

    /// <summary>
    /// Stable namespace shared by replicas that must share result entries and handles. When null, a random
    /// per-engine namespace is used (appropriate for process-local caches only).
    /// </summary>
    public string? ResultCacheNamespace { get; set; }

    /// <summary>
    /// Shared HMAC key for portable result handles. Supply at least 32 random bytes from a secret manager
    /// to every replica. When null, a random per-engine key is generated.
    /// </summary>
    public byte[]? ResultCacheHandleSecret { get; set; }

    /// <summary>Optional trusted key resolver for signed semantic security warrants.</summary>
    public ISecurityWarrantKeyResolver? WarrantKeyResolver { get; set; }

    /// <summary>Optional trusted issuer expected on incoming warrants.</summary>
    public string? ExpectedWarrantIssuer { get; set; }

    /// <summary>Optional replay store used when executing warrant-backed requests.</summary>
    public ISecurityWarrantReplayStore? WarrantReplayStore { get; set; }

    /// <summary>Optional monotonic warrant revocation store checked at request and provider boundaries.</summary>
    public ISecurityWarrantRevocationStore? WarrantRevocationStore { get; set; }

    /// <summary>Trust policy for issuers that are permitted to delegate warrant authority.</summary>
    public ISecurityWarrantDelegationTrustResolver? WarrantDelegationTrustResolver { get; set; }

    /// <summary>Canonical engine-side bounds for untrusted semantic request complexity.</summary>
    public SecurityResourceLimits SecurityResourceLimits { get; set; } = new();

    /// <summary>Optional trusted authority consulted immediately before provider execution.</summary>
    public IExecutionAuthorizationRevalidator? ExecutionAuthorizationRevalidator { get; set; }

    /// <summary>
    /// Resolves the current trusted authority state immediately before provider dispatch.
    /// Required whenever authorization evidence carries an authority version or authority fingerprint;
    /// returning null (or omitting this resolver) for versioned evidence fails closed.
    /// </summary>
    public Func<SemanticAuthorizationEvidence, CancellationToken, ValueTask<ExecutionAuthorizationAuthorityState?>>?
        ExecutionAuthorizationAuthorityResolver { get; set; }

    /// <summary>Optional mutation schema and provider for the semantic mutation pipeline.</summary>
    public IMutationSchema? MutationSchema { get; set; }

    public Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider? MutationProvider { get; set; }

    /// <summary>
    /// Optional DI-backed mutation provider factory. Use this when a singleton mutation engine
    /// needs a provider that creates a fresh scoped resource (for example an EF DbContext) per batch.
    /// </summary>
    public Func<IServiceProvider, Foundgine.Core.Execution.Mutation.IMutationBatchExecutionProvider>? MutationProviderFactory { get; set; }

    /// <summary>
    /// Optional write-ahead execution ledger for mutations. When set, a mutation whose
    /// <see cref="Foundgine.Core.Execution.ExecutionContextKeys.IdempotencyKey"/> is supplied is recorded before
    /// dispatch, replayed when already committed and refused when in doubt. Without a ledger the key is ignored.
    /// When null, an <c>IMutationExecutionLedger</c> registered in the service collection is used.
    /// </summary>
    public Foundgine.Runtime.Recovery.IMutationExecutionLedger? MutationLedger { get; set; }

    /// <summary>Refuse direct mutation execution on every protocol; only approved execution runs.</summary>
    public bool RequireMutationApproval { get; set; }

    /// <summary>
    /// Optional reconciler used to resolve in-doubt executions. When null, a registered
    /// <c>IMutationReconciler</c> is used, then the mutation provider if it implements the interface.
    /// </summary>
    public Foundgine.Core.Execution.Mutation.IMutationReconciler? MutationReconciler { get; set; }

    /// <summary>
    /// How long a mutation execution may stay <c>Started</c> before recovery may treat it as abandoned. Defaults to
    /// <see cref="FoundgineMutationEngine.DefaultLease"/>; it must exceed the longest time a provider call may run.
    /// </summary>
    public TimeSpan? MutationLeaseDuration { get; set; }

    /// <summary>Timing of the distributed recovery lease (duration, heartbeat, safety margin). Null means the defaults.</summary>
    public Foundgine.Runtime.Recovery.MutationRecoveryLeaseOptions? MutationRecoveryLease { get; set; }

    private readonly List<Type> _enabledCapabilityOrder = [];
    private readonly Dictionary<Type, Action<FoundgineCapabilityContext>> _enabledCapabilities = [];

    /// <summary>
    /// The capability marker types currently enabled, in <see cref="Enable{T}"/> call order.
    /// No optional capabilities are enabled by default; applications opt into them explicitly.
    /// </summary>
    public IReadOnlyList<Type> EnabledCapabilities => _enabledCapabilityOrder;

    /// <summary>
    /// Enables an optional capability: <c>T.Configure</c> runs once, during <c>AddFoundgine</c>, after this
    /// <c>configure</c> delegate returns. Calling <c>Enable&lt;T&gt;()</c> again for an already-enabled
    /// T moves it to the end of the application order but does not run <c>Configure</c> twice.
    /// </summary>
    public FoundgineOptions Enable<T>() where T : IFoundgineCapability
    {
        var type = typeof(T);
        _enabledCapabilityOrder.Remove(type);
        _enabledCapabilityOrder.Add(type);
        _enabledCapabilities[type] = T.Configure;
        return this;
    }

    /// <summary>
    /// Disables a previously (or default-) enabled capability. A no-op if it was never enabled.
    /// </summary>
    public FoundgineOptions Disable<T>() where T : IFoundgineCapability
    {
        var type = typeof(T);
        _enabledCapabilityOrder.Remove(type);
        _enabledCapabilities.Remove(type);
        return this;
    }

    /// <summary>Whether <typeparamref name="T"/> is currently enabled.</summary>
    public bool IsEnabled<T>() where T : IFoundgineCapability => _enabledCapabilities.ContainsKey(typeof(T));

    /// <summary>
    /// Runs every enabled capability's <c>Configure</c>, in <see cref="Enable{T}"/> order. Called by
    /// <see cref="FoundgineServiceCollectionExtensions.AddFoundgine(IServiceCollection, Action{FoundgineOptions})"/>
    /// right after the host's <c>configure</c> delegate returns.
    /// </summary>
    internal void ApplyCapabilities(IServiceCollection services)
    {
        var context = new FoundgineCapabilityContext(this, services);
        foreach (var type in _enabledCapabilityOrder)
            _enabledCapabilities[type](context);
    }
}
