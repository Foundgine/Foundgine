using System.Text.Json;
using Foundgine.Extensions.Temporal.Activities;
using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Workflow;
using Temporalio.Common;
using Temporalio.Exceptions;
using Temporalio.Workflows;
using TemporalWorkflow = Temporalio.Workflows.Workflow;

namespace Foundgine.Extensions.Temporal.Workflows;

/// <summary>
/// Generic saga-style process: ordered steps, optional human-approval gates, reverse-order compensation on
/// failure or cancellation. ERP/CRM processes (order, onboarding, invoicing, ...) are
/// <see cref="FoundgineProcessDefinition"/>s. Workflow code is deterministic: no I/O, no direct service calls.
/// </summary>
[Workflow("foundgine.process")]
public sealed class FoundgineProcessWorkflow
{
    private readonly Dictionary<string, List<FoundgineApprovalDecision>> _decisions = new(StringComparer.Ordinal);
    private readonly List<string> _completed = [];
    private readonly List<string> _compensated = [];
    private string _state = FoundgineProcessState.Running;
    private string _process = "";
    private string? _currentStep;
    private string? _pendingApproval;
    private string? _failure;
    private IntentDomainMetadata[] _domainMetadata = Array.Empty<IntentDomainMetadata>();

    [WorkflowQuery("status")]
    public FoundgineProcessStatus GetStatus() =>
        new(_process, _state, _currentStep, _completed.ToArray(), _compensated.ToArray(), _pendingApproval, _failure, MetadataStatus());

    [WorkflowQuery("domainMetadata")]
    public IReadOnlyList<FoundgineDomainMetadataStatus> GetDomainMetadata() => MetadataStatus();

    [WorkflowSignal("decision")]
    public Task DecideAsync(FoundgineApprovalDecision decision)
    {
        // The first acceptable decision per step wins, so signal retries are harmless.
        if (!_decisions.TryGetValue(decision.Step, out var received))
            _decisions[decision.Step] = received = [];
        received.Add(decision);
        return Task.CompletedTask;
    }

    [WorkflowRun]
    public async Task<FoundgineProcessResult> RunAsync(FoundgineProcessInput input)
    {
        _process = input.Definition.Name;
        var outputs = new Dictionary<string, string?>(StringComparer.Ordinal);
        var executed = new List<FoundgineProcessStep>();
        var beforeStarted = false;
        var afterDone = false;

        // The after hook for unsuccessful intents. Its own failure stays in history and never masks the cause.
        async Task AfterQuietlyAsync(string outcome)
        {
            if (!beforeStarted || afterDone) return;
            afterDone = true;
            try
            {
                // CancellationToken.None: the after hook must still run when the workflow itself was cancelled.
                await HookAsync(input, FoundgineIntentPhase.After, outputs, outcome, CancellationToken.None);
            }
            catch (ActivityFailureException)
            {
                // The intent already has its terminal cause.
            }
        }

        try
        {
            // Network I/O happens in an activity. The returned immutable snapshot is recorded in workflow history.
            var requiredDomains = input.Definition.ExpectedDomainMetadata?.Select(x => x.Domain).ToArray() ?? Array.Empty<string>();
            _domainMetadata = await TemporalWorkflow.ExecuteActivityAsync<IntentDomainMetadata[]>(
                FoundgineDomainMetadataDiscoveryActivity.ActivityName,
                [requiredDomains],
                Options(input.ActivityPolicy, TemporalWorkflow.CancellationToken));
            ValidateExpectedMetadata(input.Definition.ExpectedDomainMetadata);
            if (input.IntentHooks)
            {
                beforeStarted = true;
                await HookAsync(input, FoundgineIntentPhase.Before, outputs, null, TemporalWorkflow.CancellationToken);
            }

            foreach (var step in input.Definition.Steps)
            {
                _currentStep = step.Name;

                if (step.RequiresApproval)
                {
                    // Patched: executions recorded before this rule replay as they originally ran.
                    var separate = TemporalWorkflow.Patched("foundgine-initiator-approval") && !step.AllowInitiatorApproval;
                    FoundgineApprovalDecision? Accepted() => _decisions.GetValueOrDefault(step.Name)?.FirstOrDefault(d =>
                        !separate || !d.Approved ||
                        (!string.IsNullOrWhiteSpace(d.DecidedBy) &&
                         !string.Equals(d.DecidedBy, input.Initiator, StringComparison.Ordinal)));
                    _state = FoundgineProcessState.AwaitingApproval;
                    _pendingApproval = step.Name;
                    bool decided;
                    if (step.ApprovalTimeout is { } timeout)
                    {
                        decided = await TemporalWorkflow.WaitConditionAsync(() => Accepted() is not null, timeout);
                    }
                    else
                    {
                        await TemporalWorkflow.WaitConditionAsync(() => Accepted() is not null);
                        decided = true;
                    }
                    _pendingApproval = null;

                    var verdict = decided ? Accepted() : null;
                    if (verdict is not { Approved: true })
                    {
                        _failure = verdict is null ? "Approval timed out." : verdict.Reason ?? "Rejected.";
                        await CompensateAsync(input, executed, outputs);
                        await AfterQuietlyAsync(FoundgineProcessState.Rejected);
                        _state = FoundgineProcessState.Rejected;
                        return new(FoundgineProcessState.Rejected, outputs, _failure, MetadataStatus());
                    }
                    _state = FoundgineProcessState.Running;
                }

                var result = await TemporalWorkflow.ExecuteActivityAsync<FoundgineOperationResult>(
                    FoundgineOperationActivities.ActivityName,
                    [Request(input, step.Operation, outputs, compensation: false, integration: step.Integration, grounding: step.Grounding)],
                    Options(input.ActivityPolicy, TemporalWorkflow.CancellationToken));
                ValidateActivityMetadata(step, result);
                outputs[step.Name] = result.OutputJson;
                executed.Add(step);
                _completed.Add(step.Name);
            }

            _currentStep = null;
            if (input.Definition.Federation is not null)
            {
                try
                {
                    outputs[input.Definition.Federation.OutputEntity] =
                        FoundgineFederatedOutputStitcher.Stitch(input.Definition, outputs);
                }
                catch (Exception ex) when (ex is JsonException or InvalidOperationException or ArgumentException)
                {
                    throw new ApplicationFailureException(ex.Message, ex,
                        errorType: "FederatedStitchingFailed", nonRetryable: true);
                }
            }
            if (beforeStarted)
            {
                try
                {
                    await HookAsync(input, FoundgineIntentPhase.After, outputs, FoundgineProcessState.Completed,
                        TemporalWorkflow.CancellationToken);
                    afterDone = true;
                }
                catch (ActivityFailureException ex) when (!TemporalException.IsCanceledException(ex))
                {
                    afterDone = true; // It failed: compensate, but do not invoke it a second time.
                    throw;
                }
            }
            _state = FoundgineProcessState.Completed;
            return new(FoundgineProcessState.Completed, outputs, DomainMetadata: MetadataStatus());
        }
        catch (Exception ex) when (TemporalException.IsCanceledException(ex))
        {
            _failure = "Cancelled.";
            await CompensateAsync(input, executed, outputs);
            await AfterQuietlyAsync(FoundgineProcessState.Cancelled);
            _state = FoundgineProcessState.Cancelled;
            throw; // Preserve Temporal's Cancelled status.
        }
        catch (ActivityFailureException ex)
        {
            _failure = ex.InnerException?.Message ?? ex.Message;
            await CompensateAsync(input, executed, outputs);
            await AfterQuietlyAsync(FoundgineProcessState.Failed);
            _state = FoundgineProcessState.Failed;
            throw new ApplicationFailureException(_failure, ex, errorType: "ProcessFailed", nonRetryable: true);
        }
        catch (ApplicationFailureException ex)
        {
            _failure = ex.Message;
            await CompensateAsync(input, executed, outputs);
            await AfterQuietlyAsync(FoundgineProcessState.Failed);
            _state = FoundgineProcessState.Failed;
            throw new ApplicationFailureException(_failure, ex, errorType: "ProcessFailed", nonRetryable: true);
        }
    }

    private Task HookAsync(
        FoundgineProcessInput input, string phase, IReadOnlyDictionary<string, string?> outputs, string? outcome,
        CancellationToken cancellationToken) =>
        TemporalWorkflow.ExecuteActivityAsync(
            FoundgineOperationActivities.HookActivityName,
            [new FoundgineIntentHookRequest(phase, input, new Dictionary<string, string?>(outputs, StringComparer.Ordinal),
                _completed.ToArray(), _compensated.ToArray(), MetadataStatus(), outcome, _failure)],
            Options(input.ActivityPolicy, cancellationToken));

    private async Task CompensateAsync(
        FoundgineProcessInput input, List<FoundgineProcessStep> executed, Dictionary<string, string?> outputs)
    {
        if (executed.Count == 0) return;
        _state = FoundgineProcessState.Compensating;
        for (var i = executed.Count - 1; i >= 0; i--)
        {
            var step = executed[i];
            if (step.CompensationOperation is null) continue;
            try
            {
                // CancellationToken.None: compensation must still run when the workflow itself was cancelled.
                var compensationResult = await TemporalWorkflow.ExecuteActivityAsync<FoundgineOperationResult>(
                    FoundgineOperationActivities.ActivityName,
                    [Request(input, step.CompensationOperation, outputs, compensation: true, integration: step.Integration, grounding: step.Grounding)],
                    Options(input.ActivityPolicy, CancellationToken.None));
                ValidateActivityMetadata(step, compensationResult);
                _compensated.Add(step.Name);
            }
            catch (ActivityFailureException)
            {
                // Keep unwinding remaining steps; the process still ends Failed/Cancelled with the cause recorded.
            }
            catch (ApplicationFailureException)
            {
                // A stale or malformed compensation envelope must not prevent later compensations from running.
            }
        }
    }

    private void ValidateExpectedMetadata(IReadOnlyList<FoundgineDomainMetadataStatus>? expected)
    {
        if (expected is null) return;
        foreach (var item in expected)
        {
            var actual = _domainMetadata.FirstOrDefault(x => string.Equals(x.Domain, item.Domain, StringComparison.OrdinalIgnoreCase));
            if (actual is null || !string.Equals(actual.MetadataVersion, item.MetadataVersion, StringComparison.Ordinal) ||
                !string.Equals(actual.Fingerprint, item.Fingerprint, StringComparison.Ordinal))
                throw new ApplicationFailureException(
                    $"Domain metadata for '{item.Domain}' changed after intent compilation; the workflow plan is stale.",
                    errorType: "WorkflowPlanMetadataStale", nonRetryable: true);
        }
    }

    private IReadOnlyList<FoundgineDomainMetadataStatus> MetadataStatus() =>
        _domainMetadata.Select(x => new FoundgineDomainMetadataStatus(x.Domain, x.MetadataVersion, x.Fingerprint)).ToArray();

    private void ValidateActivityMetadata(FoundgineProcessStep step, FoundgineOperationResult result)
    {
        if (string.IsNullOrWhiteSpace(step.Integration)) return;
        var envelope = result.Metadata ?? throw new ApplicationFailureException(
            $"Integration activity '{step.Name}' did not return its intent domain metadata envelope.",
            errorType: "ActivityMetadataMissing", nonRetryable: true);
        if (step.Grounding is { } grounding &&
            !string.Equals(grounding.Domain, envelope.Domain, StringComparison.OrdinalIgnoreCase))
            throw new ApplicationFailureException(
                $"Integration activity '{step.Name}' returned metadata for a domain other than its grounded owner.",
                errorType: "ActivityMetadataDomainMismatch", nonRetryable: true);
        var snapshot = _domainMetadata.FirstOrDefault(x => string.Equals(x.Domain, envelope.Domain, StringComparison.OrdinalIgnoreCase));
        if (snapshot is null)
            throw new ApplicationFailureException($"Integration activity '{step.Name}' returned metadata for an undiscovered domain.",
                errorType: "ActivityMetadataDomainUnknown", nonRetryable: true);
        try
        {
            ActivityMetadataEnvelopeFactory.Validate(envelope, snapshot, step.Integration!);
        }
        catch (ArgumentException ex)
        {
            throw new ApplicationFailureException($"Integration activity '{step.Name}' returned metadata outside the pinned workflow snapshot.",
                ex, errorType: "ActivityMetadataInvalid", nonRetryable: true);
        }
    }

    private static FoundgineOperationRequest Request(
        FoundgineProcessInput input, string operation, IReadOnlyDictionary<string, string?> outputs, bool compensation,
        string? integration, FoundgineGroundedStepContext? grounding = null) =>
        new(operation, input.TenantId, input.Initiator, input.CorrelationId, input.PayloadJson,
            new Dictionary<string, string?>(outputs, StringComparer.Ordinal), compensation, integration, grounding,
            input.Definition.Federation);

    private static ActivityOptions Options(FoundgineActivityPolicy policy, CancellationToken cancellationToken) => new()
    {
        StartToCloseTimeout = policy.StartToCloseTimeout,
        CancellationToken = cancellationToken,
        RetryPolicy = new RetryPolicy
        {
            InitialInterval = policy.InitialInterval,
            MaximumInterval = policy.MaximumInterval,
            MaximumAttempts = policy.MaximumAttempts
        }
    };
}
