using System.Diagnostics;
using System.Security.Claims;

namespace Foundgine.Runtime;

/// <summary>Everything a domain API hook can see about one intent.</summary>
public sealed class FoundgineIntentScope
{
    /// <summary>The read, explain or capabilities command; null for mutations.</summary>
    public FoundgineIntentRequest? Request { get; init; }

    /// <summary>The typed mutation command handled by the intent handler; otherwise null.</summary>
    public FoundgineMutationIntentRequest? Mutation { get; init; }

    /// <summary>The raw mutation body handled by a mutation dispatcher; otherwise null.</summary>
    public string? MutationJson { get; init; }

    public required ClaimsPrincipal Caller { get; init; }
    public string? CorrelationId { get; init; }

    /// <summary>Per-intent state shared between the before and after methods.</summary>
    public IDictionary<string, object?> Items { get; } = new Dictionary<string, object?>(StringComparer.Ordinal);

    /// <summary>Set for the after method when the intent threw instead of returning a result.</summary>
    public Exception? Failure { get; internal set; }

    public bool IsMutation => Mutation is not null || MutationJson is not null;
}

/// <summary>
/// Base class for business logic around an intent in a domain API. Hooks run only for authenticated callers, and the
/// before method runs <b>before</b> the application boundary authorizes the intent.
/// </summary>
public class FoundgineIntentBoundaryHooks
{
    /// <summary>
    /// Return null to continue, or a failure result to reject the intent. Throwing also stops it.
    /// A successful result is not allowed: a hook cannot stand in for execution.
    /// </summary>
    public virtual Task<FoundgineIntentResult?> BeforeIntentAsync(
        FoundgineIntentScope scope, CancellationToken cancellationToken) => Task.FromResult<FoundgineIntentResult?>(null);

    /// <summary>
    /// Runs once the intent ends, including rejection, failure and cancellation. <paramref name="result"/> is null
    /// when the intent threw. It cannot change the outcome, because a mutation may already be committed.
    /// </summary>
    public virtual Task AfterIntentAsync(
        FoundgineIntentScope scope, FoundgineIntentResult? result, CancellationToken cancellationToken) =>
        Task.CompletedTask;

    /// <summary>Called when the after method throws. The default writes a safe diagnostic to <see cref="Trace"/>.</summary>
    public virtual void OnAfterIntentError(FoundgineIntentScope scope, Exception exception)
    {
        ArgumentNullException.ThrowIfNull(scope);
        ArgumentNullException.ThrowIfNull(exception);

        // Correlation IDs can originate outside the process. Strip control characters and bound their size
        // before writing them to logs; do not emit exception messages, which may contain request data.
        var correlationId = scope.CorrelationId;
        if (correlationId is not null)
        {
            correlationId = new string(correlationId.Where(character => !char.IsControl(character)).Take(128).ToArray())
                .Replace("\r", string.Empty, StringComparison.Ordinal)
                .Replace("\n", string.Empty, StringComparison.Ordinal);
        }

        Trace.TraceError(
            "Foundgine after-intent hook failed (correlation {0}); exception type: {1}",
            correlationId ?? "<none>", exception.GetType().FullName ?? exception.GetType().Name);
    }
}

/// <summary>Runs <see cref="FoundgineIntentBoundaryHooks"/> around an application's intent handler.</summary>
public sealed class FoundgineHookedIntentHandler(IFoundgineIntentHandler inner, FoundgineIntentBoundaryHooks hooks)
    : IFoundgineIntentHandler
{
    public Task<FoundgineIntentResult> HandleAsync(
        FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (caller?.Identity?.IsAuthenticated != true) return inner.HandleAsync(request, caller!, cancellationToken);
        var scope = new FoundgineIntentScope { Request = request, Caller = caller, CorrelationId = request.CorrelationId };
        return FoundgineIntentHookPipeline.RunAsync(hooks, scope,
            () => inner.HandleAsync(request, caller, cancellationToken), cancellationToken);
    }

    public Task<FoundgineIntentResult> HandleMutationAsync(
        FoundgineMutationIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        // A dispatcher that delegates to the handler is still one intent; its hooks already ran.
        if (caller?.Identity?.IsAuthenticated != true || FoundgineIntentHookPipeline.InDispatch)
            return inner.HandleMutationAsync(request, caller!, cancellationToken);
        var scope = new FoundgineIntentScope { Mutation = request, Caller = caller, CorrelationId = request.CorrelationId };
        return FoundgineIntentHookPipeline.RunAsync(hooks, scope,
            () => inner.HandleMutationAsync(request, caller, cancellationToken), cancellationToken);
    }
}

/// <summary>Runs <see cref="FoundgineIntentBoundaryHooks"/> around an application's mutation dispatcher.</summary>
public sealed class FoundgineHookedMutationDispatcher(IFoundgineMutationDispatcher inner, FoundgineIntentBoundaryHooks hooks)
    : IFoundgineMutationDispatcher
{
    public Task<FoundgineIntentResult> DispatchAsync(
        string mutationJson, ClaimsPrincipal caller, string? correlationId, CancellationToken cancellationToken = default)
    {
        if (caller?.Identity?.IsAuthenticated != true)
            return inner.DispatchAsync(mutationJson, caller!, correlationId, cancellationToken);
        var scope = new FoundgineIntentScope { MutationJson = mutationJson, Caller = caller, CorrelationId = correlationId };
        return FoundgineIntentHookPipeline.RunAsync(hooks, scope, async () =>
        {
            // Preserve the previous value for nested dispatches and restore it even when dispatch throws.
            var wasInDispatch = FoundgineIntentHookPipeline.InDispatch;
            FoundgineIntentHookPipeline.InDispatch = true;
            try
            {
                return await inner.DispatchAsync(mutationJson, caller, correlationId, cancellationToken).ConfigureAwait(false);
            }
            finally
            {
                FoundgineIntentHookPipeline.InDispatch = wasInDispatch;
            }
        }, cancellationToken);
    }
}

internal static class FoundgineIntentHookPipeline
{
    private static readonly AsyncLocal<bool> Dispatching = new();

    public static bool InDispatch
    {
        get => Dispatching.Value;
        set => Dispatching.Value = value;
    }

    public static async Task<FoundgineIntentResult> RunAsync(
        FoundgineIntentBoundaryHooks hooks, FoundgineIntentScope scope, Func<Task<FoundgineIntentResult>> inner,
        CancellationToken cancellationToken)
    {
        FoundgineIntentResult? result = null;
        try
        {
            var rejection = await hooks.BeforeIntentAsync(scope, cancellationToken).ConfigureAwait(false);
            if (rejection is { Succeeded: true })
                throw new InvalidOperationException("A before-intent hook may return only null or a failure result.");
            result = rejection ?? await inner().ConfigureAwait(false);
            return result;
        }
        catch (Exception ex)
        {
            scope.Failure = ex;
            throw;
        }
        finally
        {
            try
            {
                // CancellationToken.None: cleanup must run even when the caller has gone away.
                await hooks.AfterIntentAsync(scope, result, CancellationToken.None).ConfigureAwait(false);
            }
            catch (Exception ex)
            {
                hooks.OnAfterIntentError(scope, ex);
            }
        }
    }
}
