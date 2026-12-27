using Foundgine.Extensions.Temporal.Activities;
using Foundgine.Workflow;

namespace Foundgine.Extensions.Temporal.Contracts;

/// <summary>One step of a process: a named operation executed as a Temporal activity.</summary>
/// <param name="Name">Unique within the process; also the approval-gate and output key.</param>
/// <param name="Operation">Name of a registered <see cref="IFoundgineTemporalOperation"/>.</param>
/// <param name="CompensationOperation">Run (in reverse order) when a later step fails or the workflow is cancelled.</param>
/// <param name="RequiresApproval">Pause before the step until an approval signal arrives.</param>
/// <param name="ApprovalTimeout">Optional maximum duration to wait for approval. The workflow should follow its
/// configured timeout policy if approval is not received within this duration.</param>
/// <param name="Integration">Integration workflow.</param>
/// <param name="Grounding">Grounded semantic provenance for the step, carried from the validated intent plan; null for ungrounded steps.</param>
/// <param name="AllowInitiatorApproval">Let the process initiator approve this step. Off by default.</param>
public sealed record FoundgineProcessStep(
    string Name,
    string Operation,
    string? CompensationOperation = null,
    bool RequiresApproval = false,
    TimeSpan? ApprovalTimeout = null,
    string? Integration = null,
    FoundgineGroundedStepContext? Grounding = null,
    bool AllowInitiatorApproval = false);

/// <summary>Grounded semantic provenance carried from the validated intent plan into the activity.</summary>
public sealed record FoundgineGroundedStepContext(
    string Domain,
    string Kind,
    string Capability,
    string Version,
    string? BusinessService,
    IReadOnlyList<string> DependsOn,
    IReadOnlyList<string> Capabilities,
    IReadOnlyList<string> RequiredClaims,
    string MetadataFingerprint);

/// <summary>Server-side definition. Clients choose a process by name and never submit operations.</summary>
public sealed record FoundgineProcessDefinition(
    string Name,
    IReadOnlyList<FoundgineProcessStep> Steps,
    IReadOnlyList<FoundgineDomainMetadataStatus>? ExpectedDomainMetadata = null,
    FoundgineFederatedWorkflowContext? Federation = null);

/// <summary>Application workflow declaration retained as data; Temporal does not interpret business fields.</summary>
public sealed record FoundgineFederatedWorkflowContext(
    string Name,
    string Version,
    string IntentName,
    string IntentDescription,
    string SubjectIdentity,
    string SubjectDomain,
    string SubjectCapability,
    IReadOnlyList<string> Domains,
    string ExecutionMode,
    string Combine,
    int MaxSteps,
    string OutputEntity,
    IReadOnlyList<FoundgineFederatedOutputField> OutputFields,
    IReadOnlyList<FoundgineFederatedIdentityAnchor>? IdentityAnchors = null);

public sealed record FoundgineFederatedOutputField(string Name, string From);
public sealed record FoundgineFederatedIdentityAnchor(string Domain, string Model, string Version, string Property);

/// <summary>Activity retry/timeout policy captured at start so workflow code stays deterministic across deploys.</summary>
public sealed record FoundgineActivityPolicy(
    TimeSpan StartToCloseTimeout, int MaximumAttempts, TimeSpan InitialInterval, TimeSpan MaximumInterval);

public sealed record FoundgineProcessInput(
    string TenantId,
    string Initiator,
    string BusinessKey,
    string PayloadJson,
    FoundgineProcessDefinition Definition,
    FoundgineActivityPolicy ActivityPolicy,
    string? CorrelationId = null,
    Guid? SourceMessageId = null,
    bool IntentHooks = false);

/// <summary>Workflow-to-activity payload of one intent hook invocation.</summary>
public sealed record FoundgineIntentHookRequest(
    string Phase,
    FoundgineProcessInput Input,
    IReadOnlyDictionary<string, string?> Outputs,
    IReadOnlyList<string> CompletedSteps,
    IReadOnlyList<string> CompensatedSteps,
    IReadOnlyList<FoundgineDomainMetadataStatus> DomainMetadata,
    string? Outcome = null,
    string? Failure = null);

/// <summary>
/// Everything an intent hook can see. <paramref name="Input"/> carries the whole server-owned process: tenant,
/// initiator, business key, payload, grounded steps, federation declaration and identity anchors.
/// <paramref name="Outcome"/> and <paramref name="Failure"/> are null before the intent.
/// <paramref name="IdempotencyKey"/> is stable across retries of the same hook.
/// </summary>
public sealed record FoundgineIntentHookContext(
    string Phase,
    FoundgineProcessInput Input,
    IReadOnlyDictionary<string, string?> Outputs,
    IReadOnlyList<string> CompletedSteps,
    IReadOnlyList<string> CompensatedSteps,
    IReadOnlyList<FoundgineDomainMetadataStatus> DomainMetadata,
    string? Outcome,
    string? Failure,
    string IdempotencyKey,
    int Attempt);

public static class FoundgineIntentPhase
{
    public const string Before = "Before";
    public const string After = "After";
}

public sealed record FoundgineDomainMetadataStatus(string Domain, string MetadataVersion, string Fingerprint);

public sealed record FoundgineProcessResult(
    string Outcome,
    IReadOnlyDictionary<string, string?> Outputs,
    string? Failure = null,
    IReadOnlyList<FoundgineDomainMetadataStatus>? DomainMetadata = null);

public sealed record FoundgineProcessStatus(
    string Process,
    string State,
    string? CurrentStep,
    IReadOnlyList<string> CompletedSteps,
    IReadOnlyList<string> CompensatedSteps,
    string? PendingApprovalStep,
    string? Failure,
    IReadOnlyList<FoundgineDomainMetadataStatus>? DomainMetadata = null);

public sealed record FoundgineApprovalDecision(string Step, bool Approved, string? Reason = null, string? DecidedBy = null);

public static class FoundgineProcessState
{
    public const string Running = "Running";
    public const string AwaitingApproval = "AwaitingApproval";
    public const string Compensating = "Compensating";
    public const string Completed = "Completed";
    public const string Failed = "Failed";
    public const string Cancelled = "Cancelled";
    public const string Rejected = "Rejected";
}

public sealed record FoundgineOperationRequest(
    string Operation,
    string TenantId,
    string Initiator,
    string? CorrelationId,
    string PayloadJson,
    IReadOnlyDictionary<string, string?> Outputs,
    bool Compensation,
    string? Integration = null,
    FoundgineGroundedStepContext? Grounding = null,
    FoundgineFederatedWorkflowContext? Federation = null);

public sealed record FoundgineOperationResult(string? OutputJson = null, ActivityMetadataEnvelope? Metadata = null);
