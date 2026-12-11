using System.Security.Claims;
using System.Text.Json;

namespace Foundgine.Runtime;

/// <summary>
/// Template for an application's <see cref="IFoundgineIntentHandler"/>. It owns everything that is the same in every
/// domain API (null and authentication checks, the operation switch, intent validation, cancellation and the mapping
/// of failures to transport-neutral results) so an application supplies only what is its own: how to resolve its
/// caller, what the three read operations return and, optionally, how mutations run.
/// </summary>
/// <remarks>
/// Failures never leak exception text: the default <see cref="Classify"/> answers with fixed, caller-safe messages.
/// Override <see cref="Classify"/> to map domain exceptions (for example to <see cref="FoundgineIntentOutcome.Forbidden"/>)
/// and call the base method for everything else. Wrap the finished handler in <see cref="FoundgineHookedIntentHandler"/>
/// to add before and after logic.
/// </remarks>
/// <typeparam name="TCaller">The application's own caller type, resolved from the authenticated principal.</typeparam>
public abstract class FoundgineIntentHandlerBase<TCaller> : IFoundgineIntentHandler
{
    /// <summary>Maps the authenticated principal to the application's caller. Throw to reject the caller.</summary>
    protected abstract TCaller ResolveCaller(ClaimsPrincipal principal);

    /// <summary>Runs a read intent. <paramref name="intentJson"/> is never null or blank.</summary>
    protected abstract Task<object?> ExecuteAsync(
        TCaller caller, string intentJson, FoundgineIntentRequest request, CancellationToken cancellationToken);

    /// <summary>Plans a read intent without executing it. <paramref name="intentJson"/> is never null or blank.</summary>
    protected abstract object? Explain(TCaller caller, string intentJson, FoundgineIntentRequest request);

    /// <summary>Describes what the caller may discover.</summary>
    protected abstract object? Capabilities(TCaller caller, FoundgineIntentRequest request);

    /// <summary>Whether <see cref="MutateAsync"/> is implemented. Writes stay off (fail closed) until this is true.</summary>
    protected virtual bool SupportsMutations => false;

    /// <summary>Runs a mutation command. Called only when <see cref="SupportsMutations"/> is true.</summary>
    protected virtual Task<object?> MutateAsync(
        TCaller caller, FoundgineMutationIntentRequest request, CancellationToken cancellationToken) =>
        throw new NotSupportedException("Mutations are not implemented.");

    /// <summary>
    /// Turns a failure into a result that is safe to show the caller. The default maps
    /// <see cref="UnauthorizedAccessException"/> to Unauthenticated, <see cref="ArgumentException"/>,
    /// <see cref="FormatException"/> and <see cref="JsonException"/> to InvalidIntent, <see cref="TimeoutException"/> to
    /// Timeout and anything else to Failed.
    /// </summary>
    protected virtual FoundgineIntentResult Classify(Exception exception) => exception switch
    {
        UnauthorizedAccessException => Unauthenticated(),
        ArgumentException or FormatException or JsonException => FoundgineIntentResult.Failure(
            FoundgineIntentOutcome.InvalidIntent, "invalid_intent", "The intent is invalid."),
        TimeoutException => FoundgineIntentResult.Failure(
            FoundgineIntentOutcome.Timeout, "timeout", "The intent did not finish in time."),
        _ => FoundgineIntentResult.Failure(
            FoundgineIntentOutcome.Failed, "failed", "The intent could not be completed."),
    };

    public async Task<FoundgineIntentResult> HandleAsync(
        FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (caller?.Identity?.IsAuthenticated != true) return Unauthenticated();
        try
        {
            cancellationToken.ThrowIfCancellationRequested();
            var resolved = ResolveCaller(caller);
            object? data = request.Operation switch
            {
                FoundgineIntentOperation.Execute => await ExecuteAsync(
                    resolved, RequireIntent(request), request, cancellationToken).ConfigureAwait(false),
                FoundgineIntentOperation.Explain => Explain(resolved, RequireIntent(request), request),
                FoundgineIntentOperation.Capabilities => Capabilities(resolved, request),
                _ => throw new ArgumentOutOfRangeException(nameof(request), "Unsupported intent operation."),
            };
            return FoundgineIntentResult.Success(data);
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            return Classify(exception);
        }
    }

    public async Task<FoundgineIntentResult> HandleMutationAsync(
        FoundgineMutationIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (caller?.Identity?.IsAuthenticated != true) return Unauthenticated();
        if (!SupportsMutations)
            return FoundgineIntentResult.Failure(
                FoundgineIntentOutcome.Forbidden, "mutation_not_supported",
                "This application intent boundary does not expose mutations.");
        try
        {
            cancellationToken.ThrowIfCancellationRequested();
            var resolved = ResolveCaller(caller);
            return FoundgineIntentResult.Success(
                await MutateAsync(resolved, request, cancellationToken).ConfigureAwait(false));
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            return Classify(exception);
        }
    }

    private static FoundgineIntentResult Unauthenticated() => FoundgineIntentResult.Failure(
        FoundgineIntentOutcome.Unauthenticated, "unauthenticated", "An authenticated caller is required.");

    private static string RequireIntent(FoundgineIntentRequest request) =>
        string.IsNullOrWhiteSpace(request.IntentJson)
            ? throw new ArgumentException("An intent JSON document is required.", nameof(request))
            : request.IntentJson;
}
