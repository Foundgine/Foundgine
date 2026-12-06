namespace Foundgine.Runtime.Semantics;

/// <summary>Creates and caches one mutation engine per active model registration.</summary>
/// <remarks>Resolution is admitted only while the corresponding runtime release is ACTIVE. The selected
/// registration supplies all three mutation dependencies; there is deliberately no host-level fallback.</remarks>
public sealed class FoundgineVersionedMutationCatalog : IFoundgineVersionedMutationCatalog
{
    private readonly IFoundgineModelCatalog _models;
    private readonly IFoundgineVersionedRuntimeCatalog _runtime;
    private readonly Func<FoundgineModelRegistration, Foundgine.Runtime.IFoundgineMutations> _factory;
    private readonly object _gate = new();
    private readonly Dictionary<string, Foundgine.Runtime.IFoundgineMutations> _engines = new(StringComparer.OrdinalIgnoreCase);

    public FoundgineVersionedMutationCatalog(
        IFoundgineModelCatalog models,
        IFoundgineVersionedRuntimeCatalog runtime,
        Func<FoundgineModelRegistration, Foundgine.Runtime.IFoundgineMutations> factory)
    {
        _models = models ?? throw new ArgumentNullException(nameof(models));
        _runtime = runtime ?? throw new ArgumentNullException(nameof(runtime));
        _factory = factory ?? throw new ArgumentNullException(nameof(factory));
        _runtime.RegisterRetirementCleanup(RetireVersion);
    }

    private void RetireVersion(string label)
    {
        lock (_gate)
        {
            if (!_engines.TryGetValue(label, out var engine)) return;
            if (engine is IDisposable disposable)
            {
                try { disposable.Dispose(); }
                catch (Exception failure)
                {
                    throw new InvalidOperationException($"Failed to dispose mutation resources for semantic model '{label}'.", failure);
                }
            }
            _engines.Remove(label);
        }
    }

    public Foundgine.Runtime.IFoundgineMutations Get(string label)
    {
        var registration = _models.Get(label);
        // Hold admission while resolving/creating the engine so retirement cleanup cannot race cache population.
        using var admission = _runtime.Acquire(registration.Label);
        lock (_gate)
        {
            if (_engines.TryGetValue(registration.Label, out var existing)) return existing;
            if (registration.MutationSchema is null || registration.MutationProvider is null)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' has no version-scoped mutation schema and provider.");
            if (registration.AuthorizationPolicy is null)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' has no version-scoped authorization policy for mutations.");
            var created = _factory(registration) ?? throw new InvalidOperationException("The versioned mutation factory returned null.");
            _engines.Add(registration.Label, created);
            return created;
        }
    }

    public Foundgine.Runtime.IFoundgineMutations GetDefault() => Get(_models.DefaultLabel);

    public FoundgineVersionedMutationLease Acquire(string label)
    {
        var registration = _models.Get(label);
        var runtimeLease = _runtime.Acquire(registration.Label);
        try
        {
            lock (_gate)
            {
                if (registration.MutationSchema is null || registration.MutationProvider is null)
                    throw new InvalidOperationException($"Semantic model '{registration.Label}' has no version-scoped mutation schema and provider.");
                if (registration.AuthorizationPolicy is null)
                    throw new InvalidOperationException($"Semantic model '{registration.Label}' has no version-scoped authorization policy for mutations.");
                if (!_engines.TryGetValue(registration.Label, out var engine))
                {
                    engine = _factory(registration) ?? throw new InvalidOperationException("The versioned mutation factory returned null.");
                    _engines.Add(registration.Label, engine);
                }
                return new FoundgineVersionedMutationLease(engine, runtimeLease, registration.Label);
            }
        }
        catch { runtimeLease.Dispose(); throw; }
    }

    public FoundgineVersionedMutationLease AcquireDefault() => Acquire(_models.DefaultLabel);
}
