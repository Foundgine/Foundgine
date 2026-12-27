using System.Diagnostics;
using System.Diagnostics.Metrics;
using Foundgine.Runtime.Diagnostics;

namespace Foundgine.Providers.Tools.MCP;

public enum FoundgineMcpAuditEventType
{
    KeyActivated, KeyRotated, KeyAdded, KeyRetired, KeyRevoked,
    SessionIssued, SessionRejected, SessionTerminated, SessionTableFull,
    SseOpened, SseRejected, SseClosed
}

/// <summary>
/// A security-relevant MCP event for the host's audit trail. Events never carry secrets: no key material, no session id (a
/// short digest fingerprint identifies a session instead, see <see cref="FoundgineMcpSessionManager.Fingerprint"/>), no tokens.
/// </summary>
/// <param name="Type">Foundgine Type.</param>
/// <param name="AtUnixMilliseconds">Unix in milliseconds.</param>
/// <param name="Subject">The key id, or the session fingerprint; null when the subject was attacker-controlled garbage.</param>
/// <param name="Actor">The authenticated principal the request ran as, when known.</param>
/// <param name="Detail">Short machine-readable context such as <c>status=Expired</c> or <c>previous=k1</c>.</param>
public sealed record FoundgineMcpAuditEvent(
    FoundgineMcpAuditEventType Type, long AtUnixMilliseconds, string? Subject, string? Actor, string? Detail);

/// <summary>
/// Receives <see cref="FoundgineMcpAuditEvent"/>s. Called synchronously after the audited operation has already taken
/// effect, so keep it fast (hand off to a queue or logger). An exception thrown by a sink does not propagate: it is counted on
/// <c>foundgine.mcp.audit.sink_failures</c> and traced. A broken audit
/// pipeline must never turn a revocation or a session check into a failure or undo it. Hosts that need guaranteed delivery
/// should make the sink itself durable and alert on its own failures.
/// </summary>
public interface IFoundgineMcpAuditSink
{
    void Record(FoundgineMcpAuditEvent auditEvent);
}

internal static class FoundgineMcpAudit
{
    private static readonly Counter<long> SinkFailures =
        FoundgineRuntimeDiagnostics.Meter.CreateCounter<long>("foundgine.mcp.audit.sink_failures", "{failure}",
            "MCP audit events that a sink failed to record.");

    private static long _failures;

    internal static void Emit(IFoundgineMcpAuditSink? sink, FoundgineMcpAuditEvent auditEvent)
    {
        if (sink is null) return;
        try { sink.Record(auditEvent); }
        catch (Exception failure) { Report(auditEvent.Type, failure); } // audit must not affect the operation
    }

    // Some audited events are caller-triggered, so the trace line is sampled; the counter sees every failure.
    private static void Report(FoundgineMcpAuditEventType type, Exception failure)
    {
        SinkFailures.Add(1, new KeyValuePair<string, object?>("event", type.ToString()));
        var count = Interlocked.Increment(ref _failures);
        if (count != 1 && count % 100 != 0) return;
        try
        {
            // The exception type only: a sink's message may carry connection strings or event content.
            Trace.TraceError(
                $"Foundgine MCP audit sink failed ({failure.GetType().Name}) on {type}; {count} failure(s) so far.");
        }
        catch (Exception) { /* a broken trace listener must not affect the operation either */ }
    }
}
