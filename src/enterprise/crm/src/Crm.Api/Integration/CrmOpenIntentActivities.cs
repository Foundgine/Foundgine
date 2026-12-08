using Crm.Api.Application.Querying;
using Temporalio.Activities;
using Temporalio.Exceptions;

namespace Crm.Api.Integration;

/// <summary>
/// <c>foundgine.intent.read</c> on the CRM queue. The tenant is taken from the activity request (like every other CRM
/// activity), never from the intent. Grammar and allowlist failures are non-retryable <c>IntentRejected</c>; a missing
/// tenant is non-retryable <c>Unauthorized</c>; database failures propagate and are retried by Temporal.
/// </summary>
public sealed class CrmOpenIntentActivities(CrmIntentReader reader)
{
    [Activity("foundgine.intent.customer-candidates")]
    public async Task<IReadOnlyList<CustomerCandidate>> SearchCustomerCandidates(CustomerCandidateRequest request)
    {
        if (string.IsNullOrWhiteSpace(request.TenantId))
            throw new ApplicationFailureException("A tenant is required.", errorType: "Unauthorized", nonRetryable: true);
        if (string.IsNullOrWhiteSpace(request.CustomerName))
            return [];
        var candidates = await reader.SearchCustomersAsync(request.TenantId, request.CustomerName,
            ActivityExecutionContext.Current.CancellationToken);
        return candidates.Select(c => new CustomerCandidate(c.CustomerId, c.Name, c.Email)).ToArray();
    }

    [Activity(OpenIntentNames.ReadActivity)]
    public async Task<OpenIntentFragmentResult> Read(OpenIntentFragmentRequest request)
    {
        if (string.IsNullOrWhiteSpace(request.TenantId))
            throw new ApplicationFailureException("A tenant is required.", errorType: "Unauthorized", nonRetryable: true);

        CrmIntentSpec spec;
        try { spec = CrmIntentSpec.Parse(request.Intent); }
        catch (CrmIntentRejectedException e)
        {
            throw new ApplicationFailureException(e.Message, errorType: OpenIntentNames.IntentRejected, nonRetryable: true);
        }

        try
        {
            var (count, rows) = await reader.ReadAsync(request.TenantId, spec, ActivityExecutionContext.Current.CancellationToken);
            return new OpenIntentFragmentResult(new Dictionary<string, object?> { ["count"] = count, ["rows"] = rows });
        }
        catch (ArgumentException e) // e.g. a field the semantic model does not map
        {
            throw new ApplicationFailureException(e.Message, errorType: OpenIntentNames.IntentRejected, nonRetryable: true);
        }
        catch (UnauthorizedAccessException e)
        {
            throw new ApplicationFailureException(e.Message, errorType: "Unauthorized", nonRetryable: true);
        }
    }
}
