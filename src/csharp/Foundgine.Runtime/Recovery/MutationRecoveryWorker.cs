namespace Foundgine.Runtime.Recovery;

/// <summary>Result of one recovery pass.</summary>
public sealed record MutationRecoveryPassResult(
    int Listed, int Attempted, int Committed, int Aborted, int InProgress, int Unresolved, int NotFound, int Failed,
    int Unroutable = 0);

/// <summary>Cumulative counters of a <see cref="MutationRecoveryWorker"/>.</summary>
public sealed record MutationRecoveryWorkerStatus(
    long Passes, long FailedPasses, long Committed, long Aborted, long InProgress, long Unresolved,
    long RecordFailures, int ConsecutiveFailedPasses, DateTimeOffset? LastPassAt, string? LastFailureType, bool Running, long Unroutable = 0);

/// <summary>
/// Drives <see cref="MutationRecovery"/> on a schedule. It depends only on the provider-independent recovery API:
/// listing unresolved executions and reconciling each one. Mutual exclusion between replicas is decided per execution
/// by the distributed lease inside <see cref="MutationRecovery.ReconcileAsync(string?, string?, string, string?, string?, CancellationToken)"/>,
/// so any number of workers can run safely. Port of the Java <c>MutationRecoveryWorker</c>.
/// </summary>
public sealed class MutationRecoveryWorker
{
    private sealed record Deferral(DateTimeOffset NotBefore, int Streak);

    private readonly IMutationRecoveryRouter _router;
    private readonly MutationRecoveryWorkerOptions _options;
    private readonly TimeProvider _time;
    private readonly Func<double> _random;
    private readonly object _gate = new();
    private readonly Dictionary<string, Deferral> _deferred = [];

    private long _passes, _failedPasses, _committed, _aborted, _inProgress, _unresolved, _recordFailures, _unroutable;
    private int _consecutiveFailedPasses;
    private long _lastPassTicks; // 0 = never
    private string? _lastFailureType;
    private int _running;

    public MutationRecoveryWorker(
        MutationRecovery recovery, MutationRecoveryWorkerOptions? options = null, TimeProvider? timeProvider = null,
        Func<double>? random = null)
        : this(new SingleEngineMutationRecoveryRouter(recovery), options, timeProvider, random)
    {
    }

    /// <summary>Recovers executions of several model versions: each record goes to the engine of the version that wrote it.</summary>
    public MutationRecoveryWorker(
        IMutationRecoveryRouter router, MutationRecoveryWorkerOptions? options = null, TimeProvider? timeProvider = null,
        Func<double>? random = null)
    {
        _router = router ?? throw new ArgumentNullException(nameof(router));
        _options = (options ?? MutationRecoveryWorkerOptions.Default).Validate();
        _time = timeProvider ?? TimeProvider.System;
        _random = random ?? Random.Shared.NextDouble;
    }

    public bool Enabled => _options.Enabled;

    public MutationRecoveryWorkerStatus Status
    {
        get
        {
            var ticks = Interlocked.Read(ref _lastPassTicks);
            lock (_gate)
            {
                return new MutationRecoveryWorkerStatus(
                    Interlocked.Read(ref _passes), Interlocked.Read(ref _failedPasses), Interlocked.Read(ref _committed),
                    Interlocked.Read(ref _aborted), Interlocked.Read(ref _inProgress), Interlocked.Read(ref _unresolved),
                    Interlocked.Read(ref _recordFailures), Volatile.Read(ref _consecutiveFailedPasses),
                    ticks == 0 ? null : new DateTimeOffset(ticks, TimeSpan.Zero), _lastFailureType,
                    Volatile.Read(ref _running) == 1, Interlocked.Read(ref _unroutable));
            }
        }
    }

    /// <summary>
    /// One pass: reads unresolved executions oldest first, skips records deferred after an inconclusive attempt, and
    /// reconciles up to <c>BatchSize</c> of them with bounded concurrency. A record that throws is counted and
    /// deferred; it never stops the rest of the pass. Throws when the ledger cannot be listed, or on cancellation.
    /// </summary>
    public async Task<MutationRecoveryPassResult> RunOnceAsync(CancellationToken cancellationToken = default)
    {
        var now = _time.GetUtcNow();
        int deferredCount;
        lock (_gate) deferredCount = _deferred.Count;
        var scan = Math.Min(_options.MaxScan, _options.BatchSize + deferredCount);
        var listed = await _router.ListUnresolvedAsync(scan, cancellationToken).ConfigureAwait(false);

        var work = new List<MutationExecutionRecord>();
        lock (_gate)
        {
            var live = new HashSet<string>(listed.Select(r => r.RequestId));
            foreach (var key in _deferred.Keys.Where(k => !live.Contains(k)).ToList()) _deferred.Remove(key);
            foreach (var rec in listed)
            {
                if (work.Count == _options.BatchSize) break;
                if (_deferred.TryGetValue(rec.RequestId, out var d) && now < d.NotBefore) continue;
                work.Add(rec);
            }
        }

        int committed = 0, aborted = 0, inProgress = 0, unresolved = 0, notFound = 0, failed = 0, unroutable = 0;
        await Parallel.ForEachAsync(
            work,
            new ParallelOptions { MaxDegreeOfParallelism = _options.MaxConcurrency, CancellationToken = cancellationToken },
            async (rec, ct) =>
            {
                try
                {
                    using var route = _router.Route(rec);
                    if (route is null)
                    {
                        // No engine may reconcile it (unknown, retired or changed version): never ask another version's provider.
                        Interlocked.Increment(ref unroutable);
                        DeferWithBackoff(rec);
                        return;
                    }
                    var report = await route.Recovery.ReconcileAsync(
                        rec.Tenant, rec.Subject, rec.IdempotencyKey, rec.SemanticVersion, rec.ContractFingerprint, ct)
                        .ConfigureAwait(false);
                    switch (report.Outcome)
                    {
                        case MutationReconciliationOutcome.Committed: Interlocked.Increment(ref committed); Clear(rec); break;
                        case MutationReconciliationOutcome.Aborted: Interlocked.Increment(ref aborted); Clear(rec); break;
                        case MutationReconciliationOutcome.NotFound: Interlocked.Increment(ref notFound); Clear(rec); break;
                        case MutationReconciliationOutcome.InProgress:
                            Interlocked.Increment(ref inProgress); Defer(rec, _options.PollInterval, 0); break;
                        default: Interlocked.Increment(ref unresolved); DeferWithBackoff(rec); break;
                    }
                }
                catch (OperationCanceledException) when (ct.IsCancellationRequested)
                {
                    throw; // shutting down: the heartbeat releases the lease
                }
                catch (Exception e)
                {
                    Interlocked.Increment(ref failed);
                    lock (_gate) _lastFailureType = e.GetType().Name;
                    DeferWithBackoff(rec);
                }
            }).ConfigureAwait(false);

        Interlocked.Add(ref _committed, committed);
        Interlocked.Add(ref _aborted, aborted);
        Interlocked.Add(ref _inProgress, inProgress);
        Interlocked.Add(ref _unresolved, unresolved);
        Interlocked.Add(ref _recordFailures, failed);
        Interlocked.Add(ref _unroutable, unroutable);
        return new MutationRecoveryPassResult(
            listed.Count, work.Count, committed, aborted, inProgress, unresolved, notFound, failed, unroutable);
    }

    /// <summary>
    /// Runs passes until <paramref name="stoppingToken"/> is cancelled. A failed pass (for example an unreachable
    /// ledger) backs off exponentially and never ends the loop. Returns immediately when the worker is disabled.
    /// </summary>
    public async Task RunAsync(CancellationToken stoppingToken)
    {
        if (!_options.Enabled) return;
        if (Interlocked.Exchange(ref _running, 1) == 1)
            throw new InvalidOperationException("The recovery worker is already running.");
        try
        {
            await Task.Delay(Jitter(_options.PollInterval), _time, stoppingToken).ConfigureAwait(false); // spread the first pass across replicas
            while (!stoppingToken.IsCancellationRequested)
            {
                TimeSpan wait;
                try
                {
                    var pass = await RunOnceAsync(stoppingToken).ConfigureAwait(false);
                    Interlocked.Increment(ref _passes);
                    Interlocked.Exchange(ref _lastPassTicks, _time.GetUtcNow().UtcTicks);
                    Volatile.Write(ref _consecutiveFailedPasses, 0);
                    // A full batch means there is probably more to do: continue immediately.
                    wait = pass.Attempted >= _options.BatchSize ? TimeSpan.Zero : Jitter(_options.PollInterval);
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    return;
                }
                catch (Exception e)
                {
                    Interlocked.Increment(ref _failedPasses);
                    lock (_gate) _lastFailureType = e.GetType().Name;
                    var streak = Interlocked.Increment(ref _consecutiveFailedPasses);
                    wait = Jitter(Backoff(_options.PollInterval, streak, _options.MaxFailureBackoff));
                }
                if (wait > TimeSpan.Zero) await Task.Delay(wait, _time, stoppingToken).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
            // stopping
        }
        finally
        {
            Volatile.Write(ref _running, 0);
        }
    }

    private void Clear(MutationExecutionRecord rec)
    {
        lock (_gate) _deferred.Remove(rec.RequestId);
    }

    private void Defer(MutationExecutionRecord rec, TimeSpan delay, int streak)
    {
        lock (_gate) _deferred[rec.RequestId] = new Deferral(_time.GetUtcNow() + delay, streak);
    }

    private void DeferWithBackoff(MutationExecutionRecord rec)
    {
        lock (_gate)
        {
            var streak = _deferred.TryGetValue(rec.RequestId, out var d) ? d.Streak + 1 : 1;
            _deferred[rec.RequestId] = new Deferral(
                _time.GetUtcNow() + Backoff(_options.PollInterval, streak, _options.MaxRecordBackoff), streak);
        }
    }

    /// <summary>Deterministic exponential backoff: <c>baseDelay * 2^(attempt-1)</c>, capped at <paramref name="max"/>.</summary>
    public static TimeSpan Backoff(TimeSpan baseDelay, int attempt, TimeSpan max)
    {
        var millis = baseDelay.TotalMilliseconds * Math.Pow(2, Math.Clamp(attempt - 1, 0, 30));
        return millis >= max.TotalMilliseconds ? max : TimeSpan.FromMilliseconds(millis);
    }

    private TimeSpan Jitter(TimeSpan value)
    {
        var spread = (_random() * 2 - 1) * _options.JitterFraction;
        return TimeSpan.FromMilliseconds(Math.Max(1, value.TotalMilliseconds * (1 + spread)));
    }
}
