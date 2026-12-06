namespace Foundgine.Runtime.Semantics;

/// <summary>
/// Lazily creates one immutable execution engine per semantic model registration.
/// Resolution and lifecycle transitions are serialized so no new engine can be
/// admitted after <see cref="BeginRetirement"/> returns.
/// </summary>
public sealed class FoundgineVersionedRuntimeCatalog : IFoundgineVersionedRuntimeCatalog
{
    private readonly IFoundgineModelCatalog _models;
    private readonly Func<FoundgineModelRegistration, Foundgine.Runtime.IFoundgine> _factory;
    private readonly object _gate = new();
    private readonly Dictionary<string, Foundgine.Runtime.IFoundgine> _engines = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, FoundgineModelLifecycleState> _states = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, int> _inFlight = new(StringComparer.OrdinalIgnoreCase);
    private readonly List<Action<string>> _retirementCleanups = [];
    private readonly IFoundgineVersionLifecycleCoordinator? _coordinator;
    private readonly TimeSpan _distributedLeaseDuration;
    private readonly Dictionary<string, long> _retirementEpochs = new(StringComparer.OrdinalIgnoreCase);

    public FoundgineVersionedRuntimeCatalog(
        IFoundgineModelCatalog models,
        Func<FoundgineModelRegistration, Foundgine.Runtime.IFoundgine> factory,
        IFoundgineVersionLifecycleCoordinator? coordinator = null, TimeSpan? distributedLeaseDuration = null)
    {
        _models = models ?? throw new ArgumentNullException(nameof(models));
        _factory = factory ?? throw new ArgumentNullException(nameof(factory));
        _coordinator = coordinator;
        _distributedLeaseDuration = distributedLeaseDuration ?? TimeSpan.FromMinutes(2);
        if (_distributedLeaseDuration <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(distributedLeaseDuration));
        foreach (var label in models.Labels)
        {
            _states.Add(label, FoundgineModelLifecycleState.Active);
            _inFlight.Add(label, 0);
        }
    }

    public Foundgine.Runtime.IFoundgine Get(string label)
    {
        var registration = _models.Get(label);
        lock (_gate)
        {
            EnsureActive(registration.Label);
            if (_engines.TryGetValue(registration.Label, out var existing)) return existing;
            var created = _factory(registration) ?? throw new InvalidOperationException("The versioned runtime factory returned null.");
            _engines.Add(registration.Label, created);
            return created;
        }
    }

    public Foundgine.Runtime.IFoundgine GetDefault() => Get(_models.DefaultLabel);

    public FoundgineVersionedRuntimeLease Acquire(string label)
    {
        var registration = _models.Get(label);
        lock (_gate)
        {
            EnsureActive(registration.Label);
            if (!_engines.TryGetValue(registration.Label, out var engine))
            {
                engine = _factory(registration) ?? throw new InvalidOperationException("The versioned runtime factory returned null.");
                _engines.Add(registration.Label, engine);
            }
            var leaseId = Guid.NewGuid().ToString("N");
            var epoch = _coordinator?.AcquireLease(registration.Label, leaseId, _distributedLeaseDuration) ?? 0L;
            checked { _inFlight[registration.Label]++; }
            return new FoundgineVersionedRuntimeLease(engine, leaseId,
                () => { try { _coordinator?.ReleaseLease(registration.Label, leaseId, epoch); } finally { Release(registration.Label); } },
                epoch, _coordinator is null ? null : () => _coordinator.RenewLease(registration.Label, leaseId, epoch, _distributedLeaseDuration));
        }
    }

    public FoundgineVersionedRuntimeLease AcquireDefault() => Acquire(_models.DefaultLabel);

    private void Release(string label)
    {
        lock (_gate)
        {
            if (_inFlight[label] <= 0) throw new InvalidOperationException("Version execution lease accounting underflow.");
            _inFlight[label]--;
        }
    }

    public int GetInFlightCount(string label)
    {
        var registration = _models.Get(label);
        lock (_gate) return _coordinator?.GetSnapshot(registration.Label).ActiveLeaseCount ?? _inFlight[registration.Label];
    }

    public FoundgineModelLifecycleState GetLifecycleState(string label)
    {
        var registration = _models.Get(label);
        lock (_gate) return _coordinator?.GetSnapshot(registration.Label).State ?? _states[registration.Label];
    }

    public void BeginRetirement(string label)
    {
        var registration = _models.Get(label);
        lock (_gate)
        {
            var state = _states[registration.Label];
            if (state == FoundgineModelLifecycleState.Retired)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' is already retired.");
            if (state == FoundgineModelLifecycleState.Retiring) return;
            var epoch = _coordinator?.BeginRetirement(registration.Label) ?? 0L;
            _retirementEpochs[registration.Label] = epoch;
            _states[registration.Label] = FoundgineModelLifecycleState.Retiring;
        }
    }

    public void RegisterRetirementCleanup(Action<string> cleanup)
    {
        ArgumentNullException.ThrowIfNull(cleanup);
        lock (_gate) _retirementCleanups.Add(cleanup);
    }

    public void CompleteRetirement(string label)
    {
        var registration = _models.Get(label);
        lock (_gate)
        {
            var state = _states[registration.Label];
            if (state == FoundgineModelLifecycleState.Active)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' must enter retirement before it can be retired.");
            if (state == FoundgineModelLifecycleState.Retired) return;
            if (_inFlight[registration.Label] != 0)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' still has {_inFlight[registration.Label]} in-flight execution(s).");
            if (_coordinator is not null && _coordinator.GetSnapshot(registration.Label).ActiveLeaseCount != 0)
                throw new InvalidOperationException($"Semantic model '{registration.Label}' still has distributed execution leases.");
            // Dependent catalogs (for example mutation engines) release their version-owned resources first.
            foreach (var cleanup in _retirementCleanups) cleanup(registration.Label);
            // Release version-owned resources only after admission is closed and all leases drain.
            // Keep the release in Retiring if disposal fails so operators can retry safely.
            if (_engines.TryGetValue(registration.Label, out var engine) && engine is IDisposable disposable)
            {
                try { disposable.Dispose(); }
                catch (Exception failure)
                {
                    throw new InvalidOperationException($"Failed to dispose runtime resources for semantic model '{registration.Label}'.", failure);
                }
            }
            _engines.Remove(registration.Label);
            if (_coordinator is not null) _coordinator.CompleteRetirement(registration.Label, _retirementEpochs[registration.Label]);
            _states[registration.Label] = FoundgineModelLifecycleState.Retired;
        }
    }

    private void EnsureActive(string label)
    {
        var state = _coordinator?.GetSnapshot(label).State ?? _states[label];
        if (state != FoundgineModelLifecycleState.Active)
            throw new InvalidOperationException($"Semantic model '{label}' is {state.ToString().ToLowerInvariant()} and cannot accept new runtime resolutions.");
    }
}
