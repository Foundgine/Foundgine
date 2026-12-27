using System.Security.Claims;
using System.Text.Json;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Runtime;
using HotChocolate;
using Microsoft.AspNetCore.Http;
using Xunit;

namespace Foundgine.E2E.Tests;

public sealed class FoundgineIntentMutationGraphQLResolverTests
{
    [Fact]
    public async Task Authenticated_caller_reaches_the_dispatcher_with_the_raw_command()
    {
        var dispatcher = new Dispatcher();

        var data = await Run(dispatcher, SignedIn(), "{\"tool\":\"cancel\"}");

        Assert.Equal("{\"tool\":\"cancel\"}", dispatcher.Body);
        Assert.Equal("{\"status\":\"done\"}", data.GetRawText());
    }

    [Fact]
    public async Task Anonymous_caller_never_reaches_the_dispatcher()
    {
        var dispatcher = new Dispatcher();

        await Assert.ThrowsAsync<GraphQLException>(() => Run(dispatcher, new ClaimsPrincipal(), "{}"));

        Assert.Null(dispatcher.Body);
    }

    [Fact]
    public async Task Oversized_command_never_reaches_the_dispatcher()
    {
        var dispatcher = new Dispatcher();
        var body = "{\"x\":\"" + new string('a', FoundgineIntentMutationGraphQLResolver.MaxMutationBytes) + "\"}";

        await Assert.ThrowsAsync<GraphQLException>(() => Run(dispatcher, SignedIn(), body));

        Assert.Null(dispatcher.Body);
    }

    [Fact]
    public async Task Dispatcher_exception_is_not_described_to_the_client()
    {
        var error = await Assert.ThrowsAsync<GraphQLException>(
            () => Run(new Dispatcher(new InvalidOperationException("secret detail")), SignedIn(), "{}"));

        Assert.DoesNotContain("secret detail", error.Message);
    }

    [Fact]
    public async Task Callers_correlation_id_reaches_the_dispatcher()
    {
        var dispatcher = new Dispatcher();

        await Run(dispatcher, SignedIn(), "{}", "trace-42");

        Assert.Equal("trace-42", dispatcher.CorrelationId);
    }

    [Fact]
    public async Task Unsafe_correlation_id_is_rejected_before_dispatch()
    {
        var dispatcher = new Dispatcher();

        await Assert.ThrowsAsync<GraphQLException>(() => Run(dispatcher, SignedIn(), "{}", "not safe"));

        Assert.Null(dispatcher.Body);
    }

    private static ClaimsPrincipal SignedIn() => new(new ClaimsIdentity("test"));

    private static async Task<JsonElement> Run(Dispatcher dispatcher, ClaimsPrincipal caller, string json, string? correlationId = null)
    {
        var http = new DefaultHttpContext();
        if (correlationId is not null) http.Request.Headers[FoundgineCorrelation.Header] = correlationId;
        using var document = JsonDocument.Parse(json);
        return await new FoundgineIntentMutationGraphQLResolver()
            .FoundgineMutation(dispatcher, new Principal(caller), document.RootElement,
                [new HttpContextAccessor { HttpContext = http }]);
    }

    private sealed class Principal(ClaimsPrincipal caller) : IFoundgineIntentPrincipalProvider
    {
        public ClaimsPrincipal GetCurrentPrincipal() => caller;
    }

    private sealed class Dispatcher(Exception? failure = null) : IFoundgineMutationDispatcher
    {
        public string? Body { get; private set; }
        public string? CorrelationId { get; private set; }

        public Task<FoundgineIntentResult> DispatchAsync(
            string mutationJson, ClaimsPrincipal caller, string? correlationId, CancellationToken cancellationToken = default)
        {
            if (failure is not null) throw failure;
            Body = mutationJson;
            CorrelationId = correlationId;
            return Task.FromResult(FoundgineIntentResult.Success(new { status = "done" }));
        }
    }
}
