using Foundgine.Extensions.Temporal.Contracts;

namespace Foundgine.Extensions.Temporal.Activities;

/// <summary>
/// Override to run business logic around a whole intent in the Temporal service. Both methods run inside an activity
/// (I/O is allowed) under a worker-minted security context. Delivery is at-least-once, so overrides MUST be idempotent.
///
/// <para><see cref="BeforeIntentAsync"/> runs before the first step; throwing stops the intent.
/// <see cref="AfterIntentAsync"/> runs once the intent ends, whatever the outcome. Throwing from it on a
/// <c>Completed</c> intent compensates and fails the process; on any other outcome the original cause is kept.
/// Enable with <c>FoundgineTemporalOptions.IntentHooks</c>.</para>
/// </summary>
public class FoundgineIntentHooks
{
    public virtual Task BeforeIntentAsync(FoundgineIntentHookContext context, CancellationToken cancellationToken) =>
        Task.CompletedTask;

    public virtual Task AfterIntentAsync(FoundgineIntentHookContext context, CancellationToken cancellationToken) =>
        Task.CompletedTask;
}
