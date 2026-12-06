using System.Diagnostics;

namespace Foundgine.Runtime.Semantics;

/// <summary>Holds an admitted version execution until disposed.</summary>
/// <remarks>
/// When the catalog uses a distributed coordinator the lease is kept alive automatically: a background heartbeat renews it
/// every heartbeat interval, so work that outlives the coordinator's lease duration no longer has to call
/// <see cref="Renew"/> by hand. The lease is <i>held</i> only while the last confirmed renewal is inside its local validity
/// window (measured from before the renewal call started, so it never outlives the coordinator's lease). It is lost, and
/// <see cref="LostToken"/> is cancelled, when the coordinator refuses a renewal (expired, fenced or retired) or when no
/// renewal is confirmed within the window (a watchdog also covers renewal calls that hang). Loss is final. Protected work
/// must stop when <see cref="IsHeld"/> turns false; the coordinator and mutation providers still fence by epoch.
/// </remarks>
public sealed class FoundgineVersionedRuntimeLease : IDisposable
{
    private Action? _release;
    private readonly Func<bool>? _renew;
    private readonly TimeSpan _validity;
    private readonly TimeSpan _interval;
    private readonly CancellationTokenSource _lost = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly SemaphoreSlim _renewGate = new(1, 1);
    private readonly object _gate = new();
    private readonly Timer? _watchdog;
    private long _validFrom;
    private bool _isLost;
    private string? _lostReason;
    private volatile bool _failing;
    private int _disposed;

    public long FencingEpoch { get; }
    public string LeaseId { get; }

    internal FoundgineVersionedRuntimeLease(Foundgine.Runtime.IFoundgine engine, string leaseId, Action release, long fencingEpoch = 0,
        Func<bool>? renew = null, TimeSpan validity = default, TimeSpan heartbeatInterval = default, long acquireStartedTimestamp = 0)
    {
        Engine = engine; LeaseId = leaseId; _release = release; FencingEpoch = fencingEpoch; _renew = renew;
        _validity = validity; _interval = heartbeatInterval; _validFrom = acquireStartedTimestamp;
        if (!HeartbeatEnabled) return;
        if (heartbeatInterval <= TimeSpan.Zero || heartbeatInterval >= validity)
            throw new ArgumentOutOfRangeException(nameof(heartbeatInterval), "Heartbeat interval must be positive and shorter than the lease duration.");
        _watchdog = new Timer(_ => OnWatchdog(), null, Timeout.InfiniteTimeSpan, Timeout.InfiniteTimeSpan);
        ScheduleWatchdog(_validity - Stopwatch.GetElapsedTime(acquireStartedTimestamp));
        // A dedicated thread, not the thread pool: a renewal call that hangs must never occupy a pool thread, because a starved
        // pool would also delay the watchdog and hold back the loss signal.
        new Thread(RunLoop) { IsBackground = true, Name = "foundgine-lease-heartbeat" }.Start();
    }

    public Foundgine.Runtime.IFoundgine Engine { get; }

    private bool HeartbeatEnabled => _validity > TimeSpan.Zero;

    /// <summary>True while the work may continue: not disposed, not lost and (with a heartbeat) inside the validity window.</summary>
    public bool IsHeld
    {
        get
        {
            if (Volatile.Read(ref _disposed) != 0) return false;
            if (!HeartbeatEnabled) return true;
            long from;
            lock (_gate) { if (_isLost) return false; from = _validFrom; }
            if (Stopwatch.GetElapsedTime(from) >= _validity) { MarkLost("no renewal was confirmed within the lease validity window"); return false; }
            return true;
        }
    }

    /// <summary>Cancelled the moment the lease is lost. Never cancelled for local (coordinator-less) leases.</summary>
    public CancellationToken LostToken => _lost.Token;

    /// <summary>Why the lease was lost, or null while it is not.</summary>
    public string? LostReason { get { lock (_gate) return _lostReason; } }

    /// <summary>Throws <see cref="InvalidOperationException"/> when the lease is no longer held.</summary>
    public void ThrowIfLost()
    {
        if (!IsHeld) throw new InvalidOperationException("Version lifecycle lease is no longer held" + (LostReason is { } r ? $": {r}." : "."));
    }

    /// <summary>Renews a distributed lease now. Returns false when the lease was lost or fenced. Calling this is optional
    /// while the heartbeat runs. A coordinator failure is thrown to the caller (it is not treated as loss here).</summary>
    public bool Renew() => HeartbeatEnabled ? RenewNow(background: false) : _renew?.Invoke() ?? true;

    private void RunLoop()
    {
        try
        {
            while (IsHeld)
            {
                var delay = _failing ? TimeSpan.FromTicks(Math.Max(TimeSpan.TicksPerMillisecond, _interval.Ticks / 4)) : _interval;
                if (_stop.Token.WaitHandle.WaitOne(delay)) return; // disposed
                RenewNow(background: true);
            }
        }
        catch (Exception) { MarkLost("heartbeat failed"); } // fail closed
    }

    private bool RenewNow(bool background)
    {
        long snapshot; lock (_gate) snapshot = _validFrom;
        var wait = background ? Timeout.InfiniteTimeSpan : TimeSpan.FromTicks(Math.Max(TimeSpan.TicksPerMillisecond, (_validity - Stopwatch.GetElapsedTime(snapshot)).Ticks));
        if (!_renewGate.Wait(wait)) return IsHeld;
        try
        {
            if (!IsHeld) return false;
            var started = Stopwatch.GetTimestamp();
            bool ok;
            try { ok = _renew?.Invoke() ?? true; }
            catch (Exception) when (background)
            {
                // Ownership is neither proven nor disproven: keep going only while the last confirmed renewal is valid.
                _failing = true;
                return IsHeld;
            }
            if (!ok) { MarkLost("the coordinator refused the renewal (lease expired, fenced or version retired)"); return false; }
            if (Stopwatch.GetElapsedTime(started) >= _validity) { MarkLost("the renewal completed too late to extend the lease"); return false; }
            lock (_gate) { if (_isLost) return false; _validFrom = started; }
            _failing = false;
            ScheduleWatchdog(_validity - Stopwatch.GetElapsedTime(started));
            return true;
        }
        finally { _renewGate.Release(); }
    }

    private void ScheduleWatchdog(TimeSpan delay)
    {
        if (Volatile.Read(ref _disposed) != 0) return;
        try { _watchdog?.Change(delay < TimeSpan.Zero ? TimeSpan.Zero : delay, Timeout.InfiniteTimeSpan); }
        catch (ObjectDisposedException) { }
    }

    private void OnWatchdog()
    {
        long from;
        lock (_gate) { if (_isLost || Volatile.Read(ref _disposed) != 0) return; from = _validFrom; }
        var remaining = _validity - Stopwatch.GetElapsedTime(from);
        if (remaining <= TimeSpan.Zero) { MarkLost("no renewal was confirmed within the lease validity window"); return; }
        // Timers may fire marginally early (coarse timer resolution). Re-arm for the remainder instead of giving up: a renewal
        // that is hung never reaches ScheduleWatchdog, so this is the only thing that would ever signal the loss.
        ScheduleWatchdog(remaining);
    }

    private void MarkLost(string reason)
    {
        lock (_gate)
        {
            if (_isLost) return;
            _isLost = true;
            _lostReason = reason;
        }
        try { _watchdog?.Change(Timeout.InfiniteTimeSpan, Timeout.InfiniteTimeSpan); } catch (ObjectDisposedException) { }
        try { _lost.Cancel(); } catch (AggregateException) { /* a throwing callback must not break loss handling */ }
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        try { _stop.Cancel(); } catch (AggregateException) { }
        _watchdog?.Dispose();
        // Stop renewing before releasing so a late renewal cannot resurrect the lease.
        Interlocked.Exchange(ref _release, null)?.Invoke();
    }
}
