using Crm.Api.Application;
using Crm.Api.Integration;
using Temporalio.Exceptions;
using Xunit;

public class FulfilmentStitchStarterTests
{
    private sealed class Tenant(string tenantId, string userId = "user-1") : ITenantContext
    {
        public string TenantId { get; } = tenantId;
        public string UserId { get; } = userId;
    }

    [Fact]
    public void The_tenant_in_the_input_is_the_callers_and_the_workflow_id_is_per_request()
    {
        var input = FulfilmentStitchStarter.Build(new Tenant("acme"), 7, "corr-1");
        Assert.Equal(new FulfilmentStitchInput("acme", "corr-1", 7), input);
        Assert.Equal("FulfilmentStitch:acme:7:corr-1", FulfilmentStitchStarter.WorkflowId(input.TenantId, input.CustomerId, input.CorrelationId));
        Assert.NotEqual(
            FulfilmentStitchStarter.WorkflowId("acme", 7, "corr-1"), FulfilmentStitchStarter.WorkflowId("acme", 7, "corr-2"));
        Assert.NotEqual(
            FulfilmentStitchStarter.WorkflowId("acme", 7, "corr-1"), FulfilmentStitchStarter.WorkflowId("other", 7, "corr-1"));
    }

    [Fact]
    public void A_missing_tenant_is_unauthorized_and_a_bad_customer_id_is_rejected()
    {
        Assert.Throws<UnauthorizedAccessException>(() => FulfilmentStitchStarter.Build(new Tenant(""), 7, "corr-1"));
        Assert.Throws<ArgumentException>(() => FulfilmentStitchStarter.Build(new Tenant("acme"), 0, "corr-1"));
        Assert.Throws<ArgumentException>(() => FulfilmentStitchStarter.Build(new Tenant("acme"), 7, " "));
    }

    [Theory]
    [InlineData("Unauthorized", 403)]
    [InlineData("IntentRejected", 422)]
    [InlineData("InvalidPlan", 500)]
    [InlineData("StitchRejected", 502)]
    [InlineData("StitchStalled", 502)]
    [InlineData("SomethingElse", 502)]
    public void A_failure_type_maps_to_a_status_even_when_wrapped(string type, int expected)
    {
        var failure = new ApplicationFailureException("detail that must not reach the caller", type, nonRetryable: true);
        Assert.True(FulfilmentStitchStarter.TryMapFailure(new InvalidOperationException("outer", failure), out var status, out var error));
        Assert.Equal(expected, status);
        Assert.Equal(type, error);
    }

    [Fact]
    public void A_wait_that_ran_out_is_a_gateway_timeout_and_other_exceptions_are_not_mapped()
    {
        Assert.True(FulfilmentStitchStarter.TryMapFailure(new OperationCanceledException(), out var status, out var error));
        Assert.Equal(504, status);
        Assert.Equal("Timeout", error);
        Assert.False(FulfilmentStitchStarter.TryMapFailure(new InvalidOperationException("bug"), out _, out _));
    }
}
