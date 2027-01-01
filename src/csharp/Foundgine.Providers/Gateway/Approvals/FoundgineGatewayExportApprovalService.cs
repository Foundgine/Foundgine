using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Runtime;
using Foundgine.Runtime.Security;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Providers.Gateway.Approvals;

/// <summary>Host settings for export approval. There is deliberately no self-approval mode.</summary>
/// <param name="IsApprover">Whether a caller may approve exports. Evaluate trusted claims or warrant data only.</param>
/// <param name="IsApproverStillEligible">
/// Checked at execution with the recorded approver subject and tenant. Without it, an approver who loses the role
/// after approving must be handled by revoking the approval.
/// </param>
/// <param name="Lifetime">Time from request to last possible execution. Default ten minutes, at most 24 hours.</param>
public sealed record FoundgineGatewayExportApprovalOptions(
    Func<SecurityExecutionContext, bool> IsApprover,
    Func<string, string?, bool>? IsApproverStillEligible = null,
    TimeSpan? Lifetime = null);

public sealed record FoundgineGatewayExportReceipt(
    string Handle, string ExportId, DateTimeOffset ExpiresAt, string PlanFingerprint);

/// <summary>What an eligible approver sees before deciding.</summary>
public sealed record FoundgineGatewayExportReview(
    string ExportId, SemanticRequest Request, string RequestedBy, DateTimeOffset ExpiresAt, string PlanFingerprint);

/// <summary>
/// Export approval boundary: one subject requests, a different eligible subject in the same tenant approves, and only
/// the requester executes, once, under the requester's own current authority. The approver's authority never widens
/// what is exported.
/// </summary>
public sealed class FoundgineGatewayExportApprovalService
{
    private const string Subject = "semantic.export";

    private readonly IFoundgineExportExecutor _executor;
    private readonly IFoundgineGatewayExportApprovalStore _store;
    private readonly ISecurityExecutionContextProvider _security;
    private readonly IFoundgineGatewayEventPublisher _events;
    private readonly FoundgineGatewayExportApprovalOptions _options;
    private readonly TimeProvider _time;
    private readonly TimeSpan _lifetime;

    public FoundgineGatewayExportApprovalService(IFoundgineExportExecutor executor,
        IFoundgineGatewayExportApprovalStore store, ISecurityExecutionContextProvider security,
        IFoundgineGatewayEventPublisher events, FoundgineGatewayExportApprovalOptions options,
        TimeProvider? timeProvider = null)
    {
        _executor = executor ?? throw new ArgumentNullException(nameof(executor));
        _store = store ?? throw new ArgumentNullException(nameof(store));
        _security = security ?? throw new ArgumentNullException(nameof(security));
        _events = events ?? throw new ArgumentNullException(nameof(events));
        _options = options ?? throw new ArgumentNullException(nameof(options));
        ArgumentNullException.ThrowIfNull(options.IsApprover, nameof(options));
        _time = timeProvider ?? TimeProvider.System;
        _lifetime = options.Lifetime ?? TimeSpan.FromMinutes(10);
        if (_lifetime <= TimeSpan.Zero || _lifetime > TimeSpan.FromHours(24))
            throw new ArgumentOutOfRangeException(nameof(options),
                "Approval lifetime must be greater than zero and no more than 24 hours.");
    }

    /// <summary>Authorizes the export and records it as pending. No data is read.</summary>
    public async ValueTask<FoundgineGatewayExportReceipt> RequestAsync(
        SemanticRequest request, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        var caller = Caller("export request");
        var exportId = Guid.NewGuid().ToString("N");
        var now = _time.GetUtcNow();
        var expires = now.Add(_lifetime);

        PlanApproval plan;
        try
        {
            // Security supplied in the request is never trusted; the host context replaces it.
            plan = _executor.ApproveExportPlan(request with { Security = caller }, caller.Subject);
        }
        catch (Exception)
        {
            await _store.AppendEvidenceAsync(new FoundgineGatewayApprovalEvidence(
                    Guid.NewGuid().ToString("N"), "ExportRequestRefused", caller.Subject, caller.Tenant,
                    string.Empty, now, now) { ExportId = exportId, RequestedBy = caller.Subject }, cancellationToken)
                .ConfigureAwait(false);
            throw;
        }

        var handle = Base64Url(RandomNumberGenerator.GetBytes(32));
        var record = new FoundgineGatewayExportApproval(Digest(handle), exportId,
            plan with { Request = plan.Request with { Security = null } }, caller.Subject, caller.Tenant, expires);
        await _store.CreateAsync(record, Evidence("ExportRequested", record, caller), cancellationToken)
            .ConfigureAwait(false);
        return new FoundgineGatewayExportReceipt(handle, exportId, expires, plan.PlanFingerprint);
    }

    /// <summary>Returns the pending request to an eligible, independent approver; null otherwise.</summary>
    public async ValueTask<FoundgineGatewayExportReview?> ReviewAsync(
        string handle, CancellationToken cancellationToken = default)
    {
        var caller = Approver("export review");
        var record = await FindDecidableAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        return record is null
            ? null
            : new FoundgineGatewayExportReview(record.ExportId, record.Plan.Request, record.RequestedBy,
                record.ExpiresAt, record.Plan.PlanFingerprint);
    }

    /// <summary>Approves the exact plan the approver reviewed.</summary>
    public async ValueTask<bool> ApproveAsync(
        string handle, string planFingerprint, CancellationToken cancellationToken = default)
    {
        var caller = Approver("export approval");
        var record = await FindDecidableAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        if (record is null || !Same(record.Plan.PlanFingerprint, planFingerprint))
            return false;
        var next = record with
        {
            State = FoundgineGatewayExportState.Approved, ApprovedBy = caller.Subject,
            ApprovedAt = _time.GetUtcNow(), Version = record.Version + 1
        };
        return await _store.TryUpdateAsync(record.Version, next, Evidence("ExportApproved", next, caller),
            cancellationToken).ConfigureAwait(false);
    }

    /// <summary>Refuses a pending export. Final.</summary>
    public async ValueTask<bool> RejectAsync(string handle, CancellationToken cancellationToken = default)
    {
        var caller = Approver("export rejection");
        var record = await FindDecidableAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        if (record is null) return false;
        var next = record with { State = FoundgineGatewayExportState.Rejected, Version = record.Version + 1 };
        return await _store.TryUpdateAsync(record.Version, next, Evidence("ExportRejected", next, caller),
            cancellationToken).ConfigureAwait(false);
    }

    /// <summary>The requester or any eligible approver in the tenant may revoke an export that has not run.</summary>
    public async ValueTask<bool> RevokeAsync(string handle, CancellationToken cancellationToken = default)
    {
        var caller = Caller("export revocation");
        var record = await FindAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        if (record is null ||
            record.State is not (FoundgineGatewayExportState.Pending or FoundgineGatewayExportState.Approved) ||
            (!Same(record.RequestedBy, caller.Subject) && !_options.IsApprover(caller)))
            return false;
        var next = record with { State = FoundgineGatewayExportState.Revoked, Version = record.Version + 1 };
        return await _store.TryUpdateAsync(record.Version, next, Evidence("ExportRevoked", next, caller),
            cancellationToken).ConfigureAwait(false);
    }

    /// <summary>
    /// Executes an approved export for its requester; null when the handle is not executable by this caller.
    /// <b>At-most-once:</b> the approval is consumed before execution, so a failure needs a new request.
    /// Rows are returned only after completion evidence has been stored.
    /// </summary>
    public async Task<ExecutionResult?> ExecuteAsync(
        string handle, ExecutionContext? context = null, CancellationToken cancellationToken = default)
    {
        var caller = Caller("export execution");
        var record = await FindAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        if (record is not { State: FoundgineGatewayExportState.Approved, ApprovedBy: { } approver } ||
            !Same(record.RequestedBy, caller.Subject) || Same(approver, caller.Subject) ||
            record.ExpiresAt <= _time.GetUtcNow())
            return null;

        if (_options.IsApproverStillEligible is { } stillEligible && !stillEligible(approver, record.Tenant))
        {
            await _store.AppendEvidenceAsync(Evidence("ExportExecutionRefused", record, caller), cancellationToken)
                .ConfigureAwait(false);
            throw new UnauthorizedAccessException("The export approver is no longer eligible.");
        }

        var consumed = record with { State = FoundgineGatewayExportState.Consumed, Version = record.Version + 1 };
        if (!await _store.TryUpdateAsync(record.Version, consumed, Evidence("ExportConsumed", consumed, caller),
                cancellationToken).ConfigureAwait(false))
            return null; // revoked or already taken

        var correlationId = consumed.ExportId;
        ExecutionResult result;
        try
        {
            await _events.PublishAsync(FoundgineGatewayEventType.ExecutionStarted, Subject, correlationId,
                cancellationToken: cancellationToken).ConfigureAwait(false);
            var plan = consumed.Plan with
            {
                Request = consumed.Plan.Request with { Security = caller },
                ApprovedBy = approver,
                ApprovedAt = consumed.ApprovedAt!.Value
            };
            result = await _executor.ExecuteApprovedExportAsync(plan, context, cancellationToken)
                .ConfigureAwait(false);
        }
        catch (Exception failure)
        {
            await _store.AppendEvidenceAsync(Evidence("ExportFailed", consumed, caller), CancellationToken.None)
                .ConfigureAwait(false);
            await NotifyAsync(failure is UnauthorizedAccessException or SemanticAuthorizationException
                ? FoundgineGatewayEventType.AuthorizationDenied
                : FoundgineGatewayEventType.ExecutionFailed, correlationId).ConfigureAwait(false);
            throw;
        }

        await _store.AppendEvidenceAsync(Evidence("ExportCompleted", consumed, caller), CancellationToken.None)
            .ConfigureAwait(false);
        await NotifyAsync(FoundgineGatewayEventType.ExecutionCompleted, correlationId).ConfigureAwait(false);
        return result;
    }

    private async ValueTask NotifyAsync(FoundgineGatewayEventType type, string correlationId)
    {
        try { await _events.PublishAsync(type, Subject, correlationId).ConfigureAwait(false); }
        catch { Diagnostics.FoundgineGatewayDiagnostics.RecordHookFailure("export-notification", critical: false); }
    }

    private async ValueTask<FoundgineGatewayExportApproval?> FindAsync(
        string handle, SecurityExecutionContext caller, CancellationToken cancellationToken)
    {
        ValidateHandle(handle);
        var record = await _store.FindAsync(Digest(handle), cancellationToken).ConfigureAwait(false);
        return record is not null && Same(record.Tenant, caller.Tenant) ? record : null;
    }

    /// <summary>A pending, unexpired request that this caller did not make.</summary>
    private async ValueTask<FoundgineGatewayExportApproval?> FindDecidableAsync(
        string handle, SecurityExecutionContext caller, CancellationToken cancellationToken)
    {
        var record = await FindAsync(handle, caller, cancellationToken).ConfigureAwait(false);
        return record is { State: FoundgineGatewayExportState.Pending } &&
               !Same(record.RequestedBy, caller.Subject) && record.ExpiresAt > _time.GetUtcNow()
            ? record
            : null;
    }

    private SecurityExecutionContext Caller(string operation) =>
        _security.RequireSecurityExecutionContext("Gateway", operation);

    private SecurityExecutionContext Approver(string operation)
    {
        var caller = Caller(operation);
        return _options.IsApprover(caller)
            ? caller
            : throw new UnauthorizedAccessException("The caller is not an eligible export approver.");
    }

    private FoundgineGatewayApprovalEvidence Evidence(
        string type, FoundgineGatewayExportApproval record, SecurityExecutionContext actor) =>
        new(Guid.NewGuid().ToString("N"), type, actor.Subject, record.Tenant, record.Plan.PlanFingerprint,
            _time.GetUtcNow(), record.ExpiresAt) { ExportId = record.ExportId, RequestedBy = record.RequestedBy };

    private static bool Same(string? left, string? right) => string.Equals(left, right, StringComparison.Ordinal);

    private static void ValidateHandle(string handle)
    {
        if (handle is null || handle.Length != 43 || handle.Any(c =>
                !(c is >= 'A' and <= 'Z' or >= 'a' and <= 'z' or >= '0' and <= '9' or '-' or '_')))
            throw new ArgumentException("Export approval handle is invalid.", nameof(handle));
    }

    private static string Digest(string handle) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(handle)));

    private static string Base64Url(byte[] bytes) =>
        Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');
}
