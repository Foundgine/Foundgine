using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Extensions.Temporal.Hosting;
using HotChocolate;
using HotChocolate.Execution.Configuration;
using HotChocolate.Language;
using HotChocolate.Types;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Foundgine.Extensions.Temporal.GraphQL;

public sealed record FoundgineTemporalGraphQLSettings(
    Func<SecurityExecutionContext, bool>? CanDecide, int MaxPayloadBytes);

public sealed record WorkflowStartPayload(string WorkflowId, bool AlreadyExisted);

public sealed record WorkflowProcessPayload(
    string Process, string State, string? CurrentStep, IReadOnlyList<string> CompletedSteps,
    IReadOnlyList<string> CompensatedSteps, string? PendingApprovalStep, string? Failure);

public sealed record WorkflowStatusPayload(string WorkflowId, string TemporalStatus, WorkflowProcessPayload? Process);

[ExtendObjectType(OperationType.Query)]
public sealed class FoundgineTemporalQueries
{
    [GraphQLName("workflowStatus")]
    public async Task<WorkflowStatusPayload> Status(
        string process, string businessKey,
        [Service] FoundgineTemporalOperations operations, CancellationToken cancellationToken)
    {
        try
        {
            var (id, description) = await operations.StatusAsync(process, businessKey, cancellationToken).ConfigureAwait(false);
            var p = description.Process;
            return new(id, description.TemporalStatus, p is null ? null : new WorkflowProcessPayload(
                p.Process, p.State, p.CurrentStep, p.CompletedSteps, p.CompensatedSteps, p.PendingApprovalStep, p.Failure));
        }
        catch (FoundgineWorkflowRequestException ex) { throw new GraphQLException(ex.Message); }
    }
}

[ExtendObjectType(OperationType.Mutation)]
public sealed class FoundgineTemporalMutations
{
    [GraphQLName("startWorkflow")]
    public async Task<WorkflowStartPayload> Start(
        string process, string businessKey, string? payloadJson,
        [Service] FoundgineTemporalOperations operations, [Service] FoundgineTemporalGraphQLSettings settings,
        CancellationToken cancellationToken)
    {
        try
        {
            var result = await operations.StartAsync(process, businessKey, payloadJson, settings.MaxPayloadBytes, cancellationToken)
                .ConfigureAwait(false);
            return new(result.WorkflowId, result.AlreadyExisted);
        }
        catch (FoundgineWorkflowRequestException ex) { throw new GraphQLException(ex.Message); }
    }

    [GraphQLName("cancelWorkflow")]
    public async Task<bool> Cancel(
        string process, string businessKey,
        [Service] FoundgineTemporalOperations operations, CancellationToken cancellationToken)
    {
        try
        {
            await operations.CancelAsync(process, businessKey, cancellationToken).ConfigureAwait(false);
            return true;
        }
        catch (FoundgineWorkflowRequestException ex) { throw new GraphQLException(ex.Message); }
    }
}

[ExtendObjectType(OperationType.Mutation)]
public sealed class FoundgineTemporalDecisionMutations
{
    [GraphQLName("decideWorkflow")]
    public async Task<bool> Decide(
        string process, string businessKey, string step, bool approved, string? reason,
        [Service] FoundgineTemporalOperations operations, [Service] FoundgineTemporalGraphQLSettings settings,
        CancellationToken cancellationToken)
    {
        try
        {
            var canDecide = settings.CanDecide
                ?? throw new FoundgineWorkflowRequestException("Workflow decisions are not enabled.");
            await operations.DecideAsync(process, businessKey, step, approved, reason, canDecide, cancellationToken)
                .ConfigureAwait(false);
            return true;
        }
        catch (FoundgineWorkflowRequestException ex) { throw new GraphQLException(ex.Message); }
    }
}

[ExtendObjectType(OperationType.Mutation)]
public sealed class FoundgineTemporalIntentMutations
{
    [GraphQLName("submitWorkflowIntent")]
    public async Task<WorkflowStartPayload> Submit(
        string intent, string businessKey, string? payloadJson,
        [Service] FoundgineTemporalOperations operations, [Service] FoundgineTemporalGraphQLSettings settings,
        CancellationToken cancellationToken)
    {
        try
        {
            var result = await operations.SubmitIntentAsync(
                intent, businessKey, payloadJson, settings.MaxPayloadBytes, cancellationToken).ConfigureAwait(false);
            return new(result.WorkflowId, result.AlreadyExisted);
        }
        catch (FoundgineWorkflowRequestException ex) { throw new GraphQLException(ex.Message); }
    }
}

public static class FoundgineTemporalRequestExecutorBuilderExtensions
{
    /// <summary>
    /// Adds <c>workflowStatus</c>, <c>startWorkflow</c> and <c>cancelWorkflow</c>, and <c>decideWorkflow</c> only when
    /// <paramref name="canDecide"/> is given. The host registers the query and mutation root types, requires
    /// authorization on the GraphQL endpoint, and calls <c>AddFoundgineTemporal</c>.
    /// </summary>
    public static IRequestExecutorBuilder AddFoundgineTemporalGraphQL(
        this IRequestExecutorBuilder builder, Func<SecurityExecutionContext, bool>? canDecide = null,
        int maxPayloadBytes = FoundgineTemporalOperations.DefaultMaxPayloadBytes, bool acceptIntents = false)
    {
        ArgumentNullException.ThrowIfNull(builder);
        builder.Services.TryAddScoped<FoundgineTemporalOperations>();
        builder.Services.AddSingleton(new FoundgineTemporalGraphQLSettings(canDecide, maxPayloadBytes));
        builder.AddTypeExtension<FoundgineTemporalQueries>().AddTypeExtension<FoundgineTemporalMutations>();
        if (canDecide is not null) builder.AddTypeExtension<FoundgineTemporalDecisionMutations>();
        if (acceptIntents) builder.AddTypeExtension<FoundgineTemporalIntentMutations>();
        return builder;
    }
}
