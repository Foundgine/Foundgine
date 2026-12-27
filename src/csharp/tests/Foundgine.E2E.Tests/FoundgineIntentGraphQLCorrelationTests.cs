using System.Security.Claims;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Runtime;
using HotChocolate;
using Microsoft.AspNetCore.Http;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class FoundgineIntentGraphQLCorrelationTests
{
    [Fact]
    public async Task Callers_correlation_id_reaches_the_handler()
    {
        var handler = new Handler();

        await Run(handler, "trace-42");

        Assert.Equal("trace-42", handler.CorrelationId);
    }

    [Fact]
    public async Task Unsafe_correlation_id_is_rejected_before_the_handler()
    {
        var handler = new Handler();

        await Assert.ThrowsAsync<GraphQLException>(() => Run(handler, "not safe"));

        Assert.Null(handler.CorrelationId);
    }

    private static async Task Run(Handler handler, string correlationId)
    {
        var http = new DefaultHttpContext();
        http.Request.Headers[FoundgineCorrelation.Header] = correlationId;
        await new FoundgineIntentGraphQLResolver().FoundgineIntent(
            handler, new Principal(), [new HttpContextAccessor { HttpContext = http }], mode: "capabilities");
    }

    private sealed class Principal : IFoundgineIntentPrincipalProvider
    {
        public ClaimsPrincipal GetCurrentPrincipal() => new(new ClaimsIdentity("test"));
    }

    private sealed class Handler : IFoundgineIntentHandler
    {
        public string? CorrelationId { get; private set; }

        public Task<FoundgineIntentResult> HandleAsync(
            FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
        {
            CorrelationId = request.CorrelationId;
            return Task.FromResult(FoundgineIntentResult.Success(new { }));
        }
    }
}
