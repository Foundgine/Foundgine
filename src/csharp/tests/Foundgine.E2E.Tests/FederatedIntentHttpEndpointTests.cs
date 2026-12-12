using System.Reflection;
using Foundgine.Federation.Temporal;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Builder;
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
}