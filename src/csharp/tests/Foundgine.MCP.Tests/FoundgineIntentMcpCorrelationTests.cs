using System.Security.Claims;
using Foundgine.Providers.Tools.MCP;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Providers.Tools.MCP.Tests;

public sealed class FoundgineIntentMcpCorrelationTests
{
    [Fact]
    public async Task UsesTrustedHostCorrelationId()
    {
        var handler = new RecordingHandler();
        var tool = new FoundgineIntentMcpTools(handler, new PrincipalProvider(), new CorrelationProvider("trace-7"));

        var result = await tool.Intent(mode: "capabilities");

        Assert.NotEqual(true, result.IsError);
        Assert.Equal("trace-7", handler.Request?.CorrelationId);
    }

    [Fact]
    public async Task GeneratesCorrelationIdWhenHostValueIsBlank()
    {
        var handler = new RecordingHandler();
        var tool = new FoundgineIntentMcpTools(handler, new PrincipalProvider(), new CorrelationProvider(" "));

        var result = await tool.Intent(mode: "capabilities");

        Assert.NotEqual(true, result.IsError);
        Assert.False(string.IsNullOrWhiteSpace(handler.Request?.CorrelationId));
        Assert.Matches(@"^[A-Za-z0-9._:-]{1,128}$", handler.Request!.CorrelationId!);
    }

    [Fact]
    public async Task GeneratesCorrelationIdWhenNoProviderIsRegistered()
    {
        var handler = new RecordingHandler();
        var tool = new FoundgineIntentMcpTools(handler, new PrincipalProvider());

        var result = await tool.Intent(mode: "capabilities");

        Assert.NotEqual(true, result.IsError);
        Assert.False(string.IsNullOrWhiteSpace(handler.Request?.CorrelationId));
    }

    [Fact]
    public async Task RejectsUnsafeHostCorrelationId()
    {
        var handler = new RecordingHandler();
        var tool = new FoundgineIntentMcpTools(handler, new PrincipalProvider(), new CorrelationProvider("not safe"));

        var result = await tool.Intent(mode: "capabilities");

        Assert.True(result.IsError);
        Assert.Null(handler.Request);
    }

    private sealed class RecordingHandler : IFoundgineIntentHandler
    {
        public FoundgineIntentRequest? Request { get; private set; }

        public Task<FoundgineIntentResult> HandleAsync(
            FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken cancellationToken = default)
        {
            Request = request;
            return Task.FromResult(FoundgineIntentResult.Success(new { ok = true }));
        }
    }

    private sealed class PrincipalProvider : IFoundgineIntentPrincipalProvider
    {
        public ClaimsPrincipal GetCurrentPrincipal() =>
            new(new ClaimsIdentity([new Claim(ClaimTypes.NameIdentifier, "alice")], "test"));
    }

    private sealed class CorrelationProvider(string? value) : IFoundgineCorrelationIdProvider
    {
        public string? GetCurrentCorrelationId() => value;
    }
}
