namespace Foundgine.Runtime.Recovery;

/// <summary>
/// Keeps one <see cref="MutationRecoveryLease"/> alive for the whole time recovery work runs, independent of what that
/// work is doing (for example a long provider reconciliation). Ownership is lost, and <see cref="OwnershipLost"/> is
/// cancelled, when the ledger refuses a renewal or when no renewal has been confirmed within the lease's local validity
/// window (a watchdog covers renewal calls that hang). Loss is final: a lost heartbeat never regains ownership, and the
/// holder must not settle the mutation. The ledger still fences every write by owner, epoch and unexpired lease, so
/// this class only decides when to stop, never whether a write is allowed.
/// </summary>
public sealed class MutationRecoveryLeaseHeartbeat : IAsyncDisposable
{
    private readonly IMutationRecoveryLeaseStore _store;
    private readonly MutationRecoveryLeaseOptions _options;
    private readonly TimeProvider _time;
    private readonly CancellationTokenSource _lost = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly SemaphoreSlim _renewGate = new(1, 1);
    private readonly object _gate = new();
    private readonly ITimer _watchdog;
    private MutationRecoveryLease _lease;
    private long _validFromTimestamp;
    private string? _lostReason;
    private bool _isLost;
    private bool _renewFailing;
    private int _disposed;
    private Task? _loop;

    /// <param name="store">The ledger's lease capability.</param>
    /// <param name="lease">The lease just acquired.</param>
    /// <param name="options">Validated timing.</param>
    /// <param name="timeProvider">Clock for delays, timers and monotonic timestamps.</param>
    /// <param name="acquireStartedTimestamp">
    /// <see cref="TimeProvider.GetTimestamp"/> taken <i>before</i> the acquire call started, so that the local validity
    /// window never outlives the lease. Defaults to now.
    /// </param>
    public MutationRecoveryLeaseHeartbeat(IMutationRecoveryLeaseStore store, MutationRecoveryLease lease,
        MutationRecoveryLeaseOptions options, TimeProvider? timeProvider = null, long? acquireStartedTimestamp = null)
    {
        _store = store ?? throw new ArgumentNullException(nameof(store));
        _lease = lease ?? throw new ArgumentNullException(nameof(lease));
        _options = (options ?? throw new ArgumentNullException(nameof(options))).Validate();
        _time = timeProvider ?? TimeProvider.System;
        _validFromTimestamp = acquireStartedTimestamp ?? _time.GetTimestamp();
        var remaining = _options.EffectiveValidity - _time.GetElapsedTime(_validFromTimestamp);
        _watchdog = _time.CreateTimer(static s => ((MutationRecoveryLeaseHeartbeat)s!).OnWatchdog(), this,
            remaining > TimeSpan.Zero ? remaining : TimeSpan.Zero, Timeout.InfiniteTimeSpan);
    }

    /// <summary>The most recently confirmed lease. Use this (not the acquired one) for fenced writes and release.</summary>
    public MutationRecoveryLease Lease
    {
        get { lock (_gate) return _lease; }
    }

    /// <summary>Cancelled the moment ownership is lost. Link provider calls to it so they stop promptly.</summary>
    public CancellationToken OwnershipLost => _lost.Token;

    /// <summary>Why ownership was lost, or null while owned.</summary>
    public string? LostReason
    {
        get { lock (_gate) return _lostReason; }
    }

    /// <summary>
    /// True while the worker may still act as owner: no loss was recorded and the last confirmed renewal is inside its
    /// local validity window. Checking this also enforces the window, so it does not depend on timer scheduling.
    /// </summary>
    public bool IsOwned
    {
        get
        {
            long validFrom;
            lock (_gate)
            {
                if (_isLost) return false;
                validFrom = _validFromTimestamp;
            }
            if (_time.GetElapsedTime(validFrom) >= _options.EffectiveValidity)
            {
                MarkLost("no renewal was confirmed within the lease validity window");
                return false;
            }
            return true;
        }
    }

    /// <summary>Starts the background renewal loop. Call once.</summary>
    public void Start()
    {
        if (Volatile.Read(ref _disposed) != 0) throw new ObjectDisposedException(nameof(MutationRecoveryLeaseHeartbeat));
        lock (_gate)
        {
            if (_loop is not null) throw new InvalidOperationException("The heartbeat is already running.");
            _loop = Task.Run(RunAsync);
        }
    }

    /// <summary>Throws <see cref="MutationRecoveryOwnershipLostException"/> when ownership is not provably held.</summary>
    public void ThrowIfLost()
    {
        if (!IsOwned) throw new MutationRecoveryOwnershipLostException(LostReason ?? "recovery ownership was lost");
    }

    /// <summary>
    /// Renews immediately and returns whether ownership is still held. A transient renewal failure inside the validity
    /// window counts as still owned; a definitive refusal (or an expired window) counts as lost.
    /// </summary>
    public ValueTask<bool> ConfirmOwnershipAsync(CancellationToken cancellationToken = default)
        => RenewAsync(cancellationToken);

    private async Task RunAsync()
    {
        var token = _stop.Token;
        try
        {
            while (IsOwned)
            {
                var delay = Volatile.Read(ref _renewFailing) ? _options.EffectiveRetryDelay : _options.EffectiveHeartbeatInterval;
                await Task.Delay(delay, _time, token).ConfigureAwait(false);
                await RenewAsync(token).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            // stopped
        }
        catch (Exception e)
        {
            MarkLost("heartbeat failed: " + e.GetType().Name); // fail closed
        }
    }

    private async ValueTask<bool> RenewAsync(CancellationToken cancellationToken)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, _lost.Token);
        try
        {
            await _renewGate.WaitAsync(linked.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (_lost.IsCancellationRequested && !cancellationToken.IsCancellationRequested)
        {
            return false;
        }

        try
        {
            if (!IsOwned) return false;
            var current = Lease;
            var started = _time.GetTimestamp();
            MutationRecoveryLease? renewed;
            try
            {
                renewed = await _store.TryRenewRecoveryLeaseAsync(current, _options.Duration, linked.Token).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (_lost.IsCancellationRequested && !cancellationToken.IsCancellationRequested)
            {
                return false;
            }
            catch (OperationCanceledException)
            {
                throw;
            }
            catch (Exception)
            {
                // Transient failure: ownership cannot be proven now, but it is not disproven either. Keep acting
                // only while the last confirmed renewal is inside its validity window.
                Volatile.Write(ref _renewFailing, true);
                return IsOwned;
            }

            if (renewed is null)
            {
                MarkLost("the ledger no longer recognises this worker's recovery lease (expired or taken over)");
                return false;
            }
            if (renewed.Epoch != current.Epoch
                || !string.Equals(renewed.OwnerId, current.OwnerId, StringComparison.Ordinal)
                || !string.Equals(renewed.RequestId, current.RequestId, StringComparison.Ordinal))
            {
                MarkLost("the ledger answered a renewal with a different lease identity");
                return false;
            }

            var remaining = _options.EffectiveValidity - _time.GetElapsedTime(started);
            if (remaining <= TimeSpan.Zero)
            {
                MarkLost("the renewal completed too late to extend local ownership");
                return false;
            }

            lock (_gate)
            {
                if (_isLost) return false;
                _lease = renewed;
                _validFromTimestamp = started;
            }
            Volatile.Write(ref _renewFailing, false);
            try { _watchdog.Change(remaining, Timeout.InfiniteTimeSpan); }
            catch (ObjectDisposedException) { /* disposed concurrently */ }
            return true;
        }
        finally
        {
            _renewGate.Release();
        }
    }

    private void OnWatchdog()
    {
        // The timer may fire slightly early relative to a renewal that just landed; IsOwned re-checks the real window.
        long validFrom;
        lock (_gate)
        {
            if (_isLost) return;
            validFrom = _validFromTimestamp;
        }
        if (_time.GetElapsedTime(validFrom) >= _options.EffectiveValidity)
            MarkLost("no renewal was confirmed within the lease validity window");
    }

    private void MarkLost(string reason)
    {
        lock (_gate)
        {
            if (_isLost) return;
            _isLost = true;
            _lostReason = reason;
        }
        try { _lost.Cancel(); }
        catch (AggregateException) { /* a cancellation callback failed; ownership is lost regardless */ }
    }

    public async ValueTask DisposeAsync()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        try { _stop.Cancel(); }
        catch (AggregateException) { }
        Task? loop;
        lock (_gate) loop = _loop;
        if (loop is not null)
        {
            try { await loop.ConfigureAwait(false); }
            catch (Exception) { /* RunAsync already failed closed */ }
        }
        await _watchdog.DisposeAsync().ConfigureAwait(false);
        _stop.Dispose();
    }
}
