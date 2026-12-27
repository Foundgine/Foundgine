using System.Reflection;
using System.Text;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Federation.Temporal;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.HttpResults;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class FederatedIntentHttpEndpointTests
{
    [Fact]
    public void Submission_route_requires_authorization_and_exposes_only_intent_input()
    {
        var builder = WebApplication.CreateBuilder();
        builder.Services.AddAuthorization();
        using var app = builder.Build();
        app.MapFederatedIntentSubmission();

        var endpointBuilder = (IEndpointRouteBuilder)app;
        var dataSource = Assert.Single(endpointBuilder.DataSources);
        var endpoint = Assert.Single(dataSource.Endpoints);

        Assert.Contains(endpoint.Metadata, metadata => metadata is IAuthorizeData);
        Assert.Equal("/federation/intents", Assert.IsType<RouteEndpoint>(endpoint).RoutePattern.RawText);

        var requestFields = typeof(FederatedIntentHttpRequest).GetProperties(BindingFlags.Public | BindingFlags.Instance)
            .Select(property => property.Name).Order(StringComparer.Ordinal).ToArray();
        Assert.Equal(new[] { "BusinessKey", "Intent", "Payload" }, requestFields);
        Assert.DoesNotContain(requestFields, field => field.Contains("tenant", StringComparison.OrdinalIgnoreCase));
        Assert.DoesNotContain(requestFields, field => field.Contains("initiator", StringComparison.OrdinalIgnoreCase));
        Assert.DoesNotContain(requestFields, field => field.Contains("token", StringComparison.OrdinalIgnoreCase));
    }

    [Theory]
    [InlineData(false, 202)]
    [InlineData(true, 200)]
    public async Task Started_workflow_returns_only_its_id_and_location(bool alreadyExisted, int status)
    {
        var response = await ExecuteAsync(new FederatedIntentSubmissionResult(
            "STARTED", "planned", null!, new FoundgineWorkflowStartResult("a/w/k", alreadyExisted)));

        Assert.Equal(status, response.Status);
        Assert.Equal("/federation/workflows/a%2Fw%2Fk", response.Location);
        Assert.Equal("{\"workflowId\":\"a/w/k\",\"alreadyExisted\":" + (alreadyExisted ? "true" : "false") + "}", response.Body);
    }

    [Fact]
    public async Task Intent_that_cannot_be_grounded_returns_an_error_without_the_plan()
    {
        var response = await ExecuteAsync(new FederatedIntentSubmissionResult("UNSUPPORTED", "cannot plan", null!));

        Assert.Equal(422, response.Status);
        Assert.Equal("{\"error\":\"cannot plan\"}", response.Body);
    }

    [Fact]
    public void Denied_caller_is_forbidden_without_the_denial_detail()
    {
        var result = FederatedIntentHttpEndpoints.ToHttpResult(
            new FederatedIntentSubmissionResult("DENIED", "not authorized for: finance.read", null!),
            new DefaultHttpContext().Response);

        Assert.IsType<ForbidHttpResult>(result);
    }

    private static async Task<(int Status, string Location, string Body)> ExecuteAsync(FederatedIntentSubmissionResult submitted)
    {
        using var services = new ServiceCollection().AddLogging().BuildServiceProvider();
        var http = new DefaultHttpContext { RequestServices = services };
        using var body = new MemoryStream();
        http.Response.Body = body;

        await FederatedIntentHttpEndpoints.ToHttpResult(submitted, http.Response).ExecuteAsync(http);

        return (http.Response.StatusCode, http.Response.Headers.Location.ToString(), Encoding.UTF8.GetString(body.ToArray()));
    }
}
