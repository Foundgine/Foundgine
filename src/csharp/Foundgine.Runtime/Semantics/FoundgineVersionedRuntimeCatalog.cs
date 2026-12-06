namespace Foundgine.Runtime.Semantics;

/// <summary>
/// Lazily creates one immutable execution engine per semantic model registration.
/// </summary>
/// <remarks>
/// Local state (engines, in-flight counts, the local lifecycle state) is guarded by one lock. That lock is
/// <b>never held across a call to the lifecycle coordinator</b>: a slow or unreachable Redis/PostgreSQL must not
/// stall resolution of every other version. When a coordinator is configured it is the single source of truth for
/// lifecycle state, epochs and lease counts; the local state only keeps this process from admitting work the
/// coordinator has not yet closed, and converges to the coordinator's state. Without a coordinator, resolution and
/// lifecycle transitions are serialized by the lock, so no new engine can be admitted after
/// <see cref="BeginRetirement"/> returns.
/// </remarks>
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
    private readonly Action<string, Exception>? _onLeaseReleaseFailure;
    private readonly TimeSpan _heartbeatInterval;

    /// <param name="distributedLeaseDuration"></param>
    /// <param name="onLeaseReleaseFailure">Called with the version label and the failure when releasing a distributed
    /// lease fails. Releasing is best effort: the lease expires on the coordinator's clock, so a failed release only
    /// delays retirement; it never fails the caller's disposal. The callback must not throw (exceptions are ignored).</param>
    /// <param name="heartbeatInterval">How often a held distributed lease is renewed automatically. Null (the default) uses
    /// one third of <paramref name="distributedLeaseDuration"/>; <see cref="TimeSpan.Zero"/> disables the heartbeat (callers
    /// must then call <c>lease.Renew()</c> themselves); otherwise it must be shorter than the lease duration. Ignored without
    /// a coordinator.</param>
    /// <param name="models"></param>
    /// <param name="factory"></param>
    /// <param name="coordinator"></param>
    public FoundgineVersionedRuntimeCatalog(
        IFoundgineModelCatalog models,
        Func<FoundgineModelRegistration, Foundgine.Runtime.IFoundgine> factory,
        IFoundgineVersionLifecycleCoordinator? coordinator = null, TimeSpan? distributedLeaseDuration = null,
        Action<string, Exception>? onLeaseReleaseFailure = null, TimeSpan? heartbeatInterval = null)
    {
        _models = models ?? throw new ArgumentNullException(nameof(models));
        _factory = factory ?? throw new ArgumentNullException(nameof(factory));
        _coordinator = coordinator;
        _onLeaseReleaseFailure = onLeaseReleaseFailure;
        _distributedLeaseDuration = distributedLeaseDuration ?? TimeSpan.FromMinutes(2);
        if (_distributedLeaseDuration <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(distributedLeaseDuration));
        if (heartbeatInterval is { } hb && (hb < TimeSpan.Zero || (hb > TimeSpan.Zero && hb >= _distributedLeaseDuration)))
            throw new ArgumentOutOfRangeException(nameof(heartbeatInterval), "Heartbeat interval must be zero (disabled) or positive and shorter than the lease duration.");
        _heartbeatInterval = heartbeatInterval ?? _distributedLeaseDuration / 3;
        foreach (var label in models.Labels)
        {
            _states.Add(label, FoundgineModelLifecycleState.Active);
            _inFlight.Add(label, 0);
        }
    }

    public Foundgine.Runtime.IFoundgine Get(string label)
    {
        var registration = _models.Get(label);
        EnsureCoordinatorActive(registration.Label);
        lock (_gate)
        {
            EnsureLocallyActive(registration.Label);
            return GetOrCreateEngine(registration);
        }
    }

    public Foundgine.Runtime.IFoundgine GetDefault() => Get(_models.DefaultLabel);

    public FoundgineVersionedRuntimeLease Acquire(string label)
    {
        var registration = _models.Get(label);
        var key = registration.Label;
        Foundgine.Runtime.IFoundgine engine;
        lock (_gate)
        {
            EnsureLocallyActive(key);
            engine = GetOrCreateEngine(registration);
            // Reserve the slot before leaving the lock so a concurrent CompleteRetirement cannot dispose the
            // engine while the distributed lease is still being acquired.
            checked { _inFlight[key]++; }
        }

        var leaseId = Guid.NewGuid().ToString("N");
        var acquireStarted = System.Diagnostics.Stopwatch.GetTimestamp(); // before the call, so the local validity window never outlives the lease
        long epoch;
        try
        {
            // The coordinator admits atomically (it rejects a version that is not Active) and runs outside the lock.
            epoch = _coordinator?.AcquireLease(key, leaseId, _distributedLeaseDuration) ?? 0L;
        }
        catch
        {
            Release(key);
            throw;
        }

        var heartbeat = _coordinator is not null && _heartbeatInterval > TimeSpan.Zero;
        return new FoundgineVersionedRuntimeLease(engine, leaseId,
            () => ReleaseLease(key, leaseId, epoch),
            epoch, _coordinator is null ? null : () => _coordinator.RenewLease(key, leaseId, epoch, _distributedLeaseDuration),
            heartbeat ? _distributedLeaseDuration : default, heartbeat ? _heartbeatInterval : default, acquireStarted);
    }

    public FoundgineVersionedRuntimeLease AcquireDefault() => Acquire(_models.DefaultLabel);

    private void ReleaseLease(string key, string leaseId, long epoch)
    {
        try { _coordinator?.ReleaseLease(key, leaseId, epoch); }
        catch (Exception failure) { ReportReleaseFailure(key, failure); }
        finally { Release(key); }
    }

    private void ReportReleaseFailure(string key, Exception failure)
    {
        try { _onLeaseReleaseFailure?.Invoke(key, failure); }
        catch { /* a failing diagnostics callback must not fail disposal */ }
    }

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
        if (_coordinator is not null) return _coordinator.GetSnapshot(registration.Label).ActiveLeaseCount;
        lock (_gate) return _inFlight[registration.Label];
    }

    public FoundgineModelLifecycleState GetLifecycleState(string label)
    {
        var registration = _models.Get(label);
        if (_coordinator is not null) return _coordinator.GetSnapshot(registration.Label).State;
        lock (_gate) return _states[registration.Label];
    }

    public void BeginRetirement(string label)
    {
        var registration = _models.Get(label);
        var key = registration.Label;
        if (_coordinator is not null)
        {
            // The coordinator decides, whichever replica asks first. BeginRetirement is idempotent there and returns
            // the current epoch when retirement is already under way.
            if (_coordinator.GetSnapshot(key).State == FoundgineModelLifecycleState.Retired)
                throw AlreadyRetired(key);
            _coordinator.BeginRetirement(key);
        }

        lock (_gate)
        {
            var state = _states[key];
            if (state == FoundgineModelLifecycleState.Retired) throw AlreadyRetired(key);
            if (state == FoundgineModelLifecycleState.Active) _states[key] = FoundgineModelLifecycleState.Retiring;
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
        var key = registration.Label;

        if (_coordinator is null)
        {
            lock (_gate)
            {
                var state = _states[key];
                if (state == FoundgineModelLifecycleState.Active) throw MustBeginRetirement(key);
                if (state == FoundgineModelLifecycleState.Retired) return;
                if (_inFlight[key] != 0) throw StillInFlight(key);
                ReleaseLocalResources(key);
                _states[key] = FoundgineModelLifecycleState.Retired;
            }
            return;
        }

        // Coordinator mode. Read the authoritative state first (outside the lock). A replica that did not start the
        // retirement itself still completes it: the epoch comes from the snapshot, not from local bookkeeping.
        var snapshot = _coordinator.GetSnapshot(key);
        if (snapshot.State == FoundgineModelLifecycleState.Active) throw MustBeginRetirement(key);

        lock (_gate)
        {
            if (_states[key] == FoundgineModelLifecycleState.Retired) return;
            // Converge local admission with the cluster state so nothing new starts here while we dispose.
            if (_states[key] == FoundgineModelLifecycleState.Active) _states[key] = FoundgineModelLifecycleState.Retiring;
            if (_inFlight[key] != 0) throw StillInFlight(key);
            if (snapshot.State == FoundgineModelLifecycleState.Retired)
            {
                // Another replica already completed retirement: release only what this process owns.
                ReleaseLocalResources(key);
                _states[key] = FoundgineModelLifecycleState.Retired;
                return;
            }

            if (snapshot.ActiveLeaseCount != 0)
                throw new InvalidOperationException($"Semantic model '{key}' still has distributed execution leases.");
            // Keep the release in Retiring if disposal fails so operators can retry safely.
            ReleaseLocalResources(key);
        }

        // The coordinator re-checks the lease count and the epoch atomically.
        _coordinator.CompleteRetirement(key, snapshot.FencingEpoch);
        lock (_gate) _states[key] = FoundgineModelLifecycleState.Retired;
    }

    // Caller holds _gate. No coordinator calls in here.
    private void ReleaseLocalResources(string key)
    {
        // Dependent catalogs (for example mutation engines) release their version-owned resources first.
        foreach (var cleanup in _retirementCleanups) cleanup(key);
        if (_engines.TryGetValue(key, out var engine) && engine is IDisposable disposable)
        {
            try { disposable.Dispose(); }
            catch (Exception failure)
            {
                throw new InvalidOperationException($"Failed to dispose runtime resources for semantic model '{key}'.", failure);
            }
        }
        _engines.Remove(key);
    }

    // Caller holds _gate.
    private Foundgine.Runtime.IFoundgine GetOrCreateEngine(FoundgineModelRegistration registration)
    {
        if (_engines.TryGetValue(registration.Label, out var existing)) return existing;
        var created = _factory(registration) ?? throw new InvalidOperationException("The versioned runtime factory returned null.");
        _engines.Add(registration.Label, created);
        return created;
    }

    // Remote check, never called under the lock.
    private void EnsureCoordinatorActive(string label)
    {
        if (_coordinator is null) return;
        var state = _coordinator.GetSnapshot(label).State;
        if (state != FoundgineModelLifecycleState.Active) throw NotActive(label, state);
    }

    // Caller holds _gate.
    private void EnsureLocallyActive(string label)
    {
        var state = _states[label];
        if (state != FoundgineModelLifecycleState.Active) throw NotActive(label, state);
    }

    private static InvalidOperationException NotActive(string label, FoundgineModelLifecycleState state) =>
        new($"Semantic model '{label}' is {state.ToString().ToLowerInvariant()} and cannot accept new runtime resolutions.");

    private static InvalidOperationException AlreadyRetired(string key) => new($"Semantic model '{key}' is already retired.");
    private static InvalidOperationException MustBeginRetirement(string key) =>
        new($"Semantic model '{key}' must enter retirement before it can be retired.");
    private static InvalidOperationException StillInFlight(string key) =>
        new($"Semantic model '{key}' still has in-flight execution(s).");
}
