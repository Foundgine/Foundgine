using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Workflow;
using Foundgine.Extensions.Temporal.Observability;
using Foundgine.Extensions.Temporal.Security;
using Temporalio.Activities;
using Temporalio.Exceptions;

namespace Foundgine.Extensions.Temporal.Activities;

/// <summary>Context given to an operation. The idempotency key is stable across retries of the same activity.</summary>
public sealed record FoundgineOperationContext(
    string TenantId,
    string Initiator,
    string? CorrelationId,
    string PayloadJson,
    IReadOnlyDictionary<string, string?> Outputs,
    string IdempotencyKey,
    string IsCompensation,
    int Attempt,
    string? Integration = null,
    FoundgineGroundedStepContext? Grounding = null,
    FoundgineFederatedWorkflowContext? Federation = null);

/// <summary>
/// A unit of business work. Implementations are resolved from the activity scope, so they can inject
/// IFoundgineGatewayExecution / IFoundgine and run through Foundgine's authorization boundary. They MUST be
/// idempotent: Temporal delivers activities at-least-once.
/// </summary>
public interface IFoundgineTemporalOperation
{
    string Name { get; }
    Task<FoundgineOperationResult> ExecuteAsync(FoundgineOperationContext context, CancellationToken cancellationToken);
}

/// <summary>Throw to fail the step without Temporal retrying it (validation failure, business rule, denial).</summary>
public sealed class FoundgineNonRetryableOperationException(string message, Exception? inner = null)
    : Exception(message, inner);

public sealed class FoundgineOperationActivities(
    IEnumerable<IFoundgineTemporalOperation> operations,
    IFoundgineTemporalSecurityContextFactory securityFactory,
    FoundgineTemporalSecurityScope securityScope,
    FoundgineIntentHooks? hooks = null)
{
    public const string ActivityName = "foundgine.operation.execute";
    public const string HookActivityName = "foundgine.intent.hook";

    [Activity(ActivityName)]
    public async Task<FoundgineOperationResult> ExecuteAsync(FoundgineOperationRequest request)
    {
        var activity = ActivityExecutionContext.Current;
        var info = activity.Info;
        var ct = activity.CancellationToken;

        var operation = operations.FirstOrDefault(o => string.Equals(o.Name, request.Operation, StringComparison.Ordinal))
            ?? throw new ApplicationFailureException(
                $"No Foundgine operation named '{request.Operation}' is registered on this worker.",
                errorType: "OperationNotRegistered", nonRetryable: true);

        using var span = FoundgineTemporalDiagnostics.StartOperation(request.Operation, request.Compensation);
        return await SecuredAsync(request.TenantId, request.Initiator, ct, () => operation.ExecuteAsync(
            new FoundgineOperationContext(
                request.TenantId, request.Initiator, request.CorrelationId, request.PayloadJson, request.Outputs,
                $"{info.WorkflowId}:{info.ActivityId}",
                IsCompensation: request.Compensation.ToString(), Attempt: info.Attempt, Integration: request.Integration,
                Grounding: request.Grounding, Federation: request.Federation), ct)).ConfigureAwait(false);
    }

    [Activity(HookActivityName)]
    public async Task ExecuteIntentHookAsync(FoundgineIntentHookRequest request)
    {
        var activity = ActivityExecutionContext.Current;
        var info = activity.Info;
        var ct = activity.CancellationToken;
        var context = new FoundgineIntentHookContext(request.Phase, request.Input, request.Outputs,
            request.CompletedSteps, request.CompensatedSteps, request.DomainMetadata, request.Outcome, request.Failure,
            $"{info.WorkflowId}:{info.ActivityId}", info.Attempt);
        var target = hooks ?? new FoundgineIntentHooks();

        await SecuredAsync(request.Input.TenantId, request.Input.Initiator, ct, async () =>
        {
            await (request.Phase == FoundgineIntentPhase.Before
                ? target.BeforeIntentAsync(context, ct)
                : target.AfterIntentAsync(context, ct)).ConfigureAwait(false);
            return true;
        }).ConfigureAwait(false);
    }

    private async Task<T> SecuredAsync<T>(string tenantId, string initiator, CancellationToken ct, Func<Task<T>> work)
    {
        try
        {
            var first = await securityFactory.CreateAsync(tenantId, initiator, ct).ConfigureAwait(false);
            // Each Foundgine call inside the work needs its own single-use warrant (see FoundgineTemporalSecurityScope).
            securityScope.Set(first, () => securityFactory.CreateAsync(tenantId, initiator, ct)
                .AsTask().GetAwaiter().GetResult());

            return await work().ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (FoundgineNonRetryableOperationException ex)
        {
            throw new ApplicationFailureException(ex.Message, ex, errorType: "OperationRejected", nonRetryable: true);
        }
        catch (UnauthorizedAccessException ex)
        {
            // Authorization failures are deterministic; retrying cannot fix them.
            throw new ApplicationFailureException(ex.Message, ex, errorType: "Unauthorized", nonRetryable: true);
        }
    }
}
