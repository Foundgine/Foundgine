using System.Security.Claims;
using Foundgine.Runtime;

namespace Foundgine.SupplyChain.Advanced.Yaml.Intent;

/// <summary>
/// Application adapter between the reusable Foundgine protocol integrations and the
/// Supply Chain semantic service. It is intentionally kept in the sample application:
/// caller mapping, error classification and the Supply Chain intent contract are not
/// provider responsibilities. The null and authentication checks, intent validation,
/// cancellation and fail-closed mutations come from <see cref="FoundgineIntentHandlerBase{TCaller}"/>.
/// </summary>
public sealed class SupplyChainIntentHandler(SupplyChainIntentService service)
    : FoundgineIntentHandlerBase<IntentCaller>
{
    protected override IntentCaller ResolveCaller(ClaimsPrincipal principal) =>
        IntentCaller.Resolve(principal, service.KnownTenants);

    protected override async Task<object?> ExecuteAsync(
        IntentCaller caller, string intentJson, FoundgineIntentRequest request, CancellationToken cancellationToken) =>
        await service.ExecuteAsync(caller, intentJson, cancellationToken).ConfigureAwait(false);

    protected override object? Explain(IntentCaller caller, string intentJson, FoundgineIntentRequest request) =>
        service.Explain(caller, intentJson);

    protected override object? Capabilities(IntentCaller caller, FoundgineIntentRequest request) =>
        service.Capabilities(caller);

    // The service classifies with the statuses of the sample's wire format and its own caller-safe messages; the
    // shared contract is neutral, so map the statuses onto outcomes here.
    protected override FoundgineIntentResult Classify(Exception exception)
    {
        if (exception is UnauthorizedAccessException)
            return FoundgineIntentResult.Failure(
                FoundgineIntentOutcome.Unauthenticated, "unauthenticated", exception.Message);

        var failure = SupplyChainIntentService.Classify(exception);
        return FoundgineIntentResult.Failure(Outcome(failure), failure.Type, failure.Message);
    }

    private static FoundgineIntentOutcome Outcome(SupplyChainIntentService.Failure failure) => failure.Status switch
    {
        400 => FoundgineIntentOutcome.InvalidIntent,
        403 => FoundgineIntentOutcome.Forbidden,
        504 => FoundgineIntentOutcome.Timeout,
        _ => FoundgineIntentOutcome.Failed
    };
}
