using System.Runtime.CompilerServices;
using System.Security.Claims;
using System.Text.Json;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>Drives the shared base handler vectors (src/conformance/intent-handler-base-scenarios.json) and the C# specifics.</summary>
public sealed class FoundgineIntentHandlerBaseTests
{
    private static JsonDocument Fixture()
    {
        const string name = "intent-handler-base-scenarios.json";
        var overrideDir = Environment.GetEnvironmentVariable("FOUNDGINE_CONFORMANCE_DIR");
        if (overrideDir is not null) return JsonDocument.Parse(File.ReadAllText(Path.Combine(overrideDir, name)));
        for (var d = new DirectoryInfo(AppContext.BaseDirectory); d is not null; d = d.Parent)
        {
            var candidate = Path.Combine(d.FullName, "conformance", name);
            if (File.Exists(candidate)) return JsonDocument.Parse(File.ReadAllText(candidate));
        }
        throw new FileNotFoundException("Conformance vectors not found; set FOUNDGINE_CONFORMANCE_DIR.");
    }

    public static IEnumerable<object[]> Ids()
    {
        using var doc = Fixture();
        foreach (var s in doc.RootElement.GetProperty("scenarios").EnumerateArray())
            yield return [s.GetProperty("id").GetString()!];
    }

    private static readonly ClaimsPrincipal Authenticated = new(new ClaimsIdentity("test"));
    private static readonly FoundgineMutationIntentRequest Mutation = FoundgineMutationIntentRequest.Execute(
        (SemanticMutationRequest)RuntimeHelpers.GetUninitializedObject(typeof(SemanticMutationRequest)));

    private static readonly Exception NullResult = new InvalidOperationException("the handler returns no result");

    private sealed class Handler(List<string> log, string? failAt, Exception? failure, bool mutations = true)
        : FoundgineIntentHandlerBase<string>
    {
        protected override bool SupportsMutations => mutations;

        private void Step(string name, string stage)
        {
            log.Add(name);
            if (failAt == stage && failure is not null) throw failure;
        }

        protected override string ResolveCaller(ClaimsPrincipal principal)
        {
            Step("resolve", "resolver");
            return "caller";
        }

        protected override Task<object?> ExecuteAsync(string caller, string intentJson, FoundgineIntentRequest request, CancellationToken ct)
        {
            if (failAt == "operation" && ReferenceEquals(failure, NullResult)) { log.Add("execute"); return null!; }
            Step("execute", "operation");
            return Task.FromResult<object?>("execute");
        }

        protected override object? Explain(string caller, string intentJson, FoundgineIntentRequest request)
        {
            Step("explain", "operation");
            return "explain";
        }

        protected override object? Capabilities(string caller, FoundgineIntentRequest request)
        {
            Step("capabilities", "operation");
            return "capabilities";
        }

        protected override Task<object?> MutateAsync(string caller, FoundgineMutationIntentRequest request, CancellationToken ct)
        {
            if (failAt == "operation" && ReferenceEquals(failure, NullResult)) { log.Add("mutate"); return null!; }
            Step("mutate", "operation");
            return Task.FromResult<object?>("mutation");
        }
    }

    private static Exception? Failure(string? kind) => kind switch
    {
        null => null,
        "unauthorized" => new UnauthorizedAccessException("secret"),
        "invalid" => new ArgumentException("secret"),
        "timeout" => new TimeoutException("secret"),
        "other" => new InvalidOperationException("secret"),
        "nullResult" => NullResult,
        "parse" => new FormatException("secret"),
        _ => throw new InvalidOperationException("Unknown failure " + kind),
    };

    private static string? Text(JsonElement e) => e.ValueKind == JsonValueKind.Null ? null : e.GetString();

    [Theory]
    [MemberData(nameof(Ids))]
    public async Task Scenario_matches_the_shared_contract(string id)
    {
        using var doc = Fixture();
        var s = doc.RootElement.GetProperty("scenarios").EnumerateArray().Single(e => e.GetProperty("id").GetString() == id);
        var log = new List<string>();
        var handler = new Handler(log, Text(s.GetProperty("failAt")), Failure(Text(s.GetProperty("failure"))),
            s.GetProperty("supportsMutations").GetBoolean());
        var caller = s.GetProperty("caller").GetString() == "authenticated" ? Authenticated : new ClaimsPrincipal(new ClaimsIdentity());
        var operation = s.GetProperty("operation").GetString();

        var result = operation switch
        {
            "mutation" => await handler.HandleMutationAsync(Mutation, caller),
            "execute" => await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Execute, "{}"), caller),
            "explain" => await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Explain, "{}"), caller),
            _ => await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities), caller),
        };

        var expect = s.GetProperty("expect");
        Assert.Equal(expect.GetProperty("calls").EnumerateArray().Select(e => e.GetString()), log);
        Assert.Equal(expect.GetProperty("outcome").GetString(), result.Outcome.ToString(), ignoreCase: true);
        Assert.Equal(Text(expect.GetProperty("errorCode")), result.ErrorCode);
        Assert.Equal(Text(expect.GetProperty("message")), result.ErrorMessage);
        Assert.Equal(Text(expect.GetProperty("data")), result.Data as string);
        Assert.DoesNotContain("secret", result.ErrorMessage ?? "");
    }

    [Fact]
    public async Task A_missing_intent_document_is_an_invalid_intent()
    {
        var log = new List<string>();
        var result = await new Handler(log, null, null).HandleAsync(
            new FoundgineIntentRequest(FoundgineIntentOperation.Execute, "  "), Authenticated);
        Assert.Equal(FoundgineIntentOutcome.InvalidIntent, result.Outcome);
        Assert.Equal(["resolve"], log);
    }

    [Theory]
    [InlineData(typeof(FormatException))]
    [InlineData(typeof(JsonException))]
    public async Task Parse_failures_are_invalid_intents(Type type)
    {
        var result = await new Handler([], "operation", (Exception)Activator.CreateInstance(type, "secret")!).HandleAsync(
            new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities), Authenticated);
        Assert.Equal(FoundgineIntentOutcome.InvalidIntent, result.Outcome);
    }

    [Fact]
    public async Task Cancellation_propagates_instead_of_becoming_a_result()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() => new Handler([], null, null).HandleAsync(
            new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities), Authenticated, cts.Token));
    }

    private sealed class ForbiddingHandler : FoundgineIntentHandlerBase<string>
    {
        protected override string ResolveCaller(ClaimsPrincipal principal) => "caller";
        protected override Task<object?> ExecuteAsync(string c, string j, FoundgineIntentRequest r, CancellationToken ct) => throw new NotImplementedException();
        protected override object? Explain(string c, string j, FoundgineIntentRequest r) => throw new NotImplementedException();
        protected override object? Capabilities(string c, FoundgineIntentRequest r) => throw new FieldAccessException("policy");

        protected override FoundgineIntentResult Classify(Exception exception) => exception is FieldAccessException
            ? FoundgineIntentResult.Failure(FoundgineIntentOutcome.Forbidden, "policy", "Not allowed.")
            : base.Classify(exception);
    }

    [Fact]
    public async Task Classify_can_be_overridden_for_domain_failures_and_falls_back_to_the_default()
    {
        var handler = new ForbiddingHandler();
        var forbidden = await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities), Authenticated);
        Assert.Equal(("policy", FoundgineIntentOutcome.Forbidden), (forbidden.ErrorCode, forbidden.Outcome));
        var other = await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Execute, "{}"), Authenticated);
        Assert.Equal("failed", other.ErrorCode);
    }

    [Fact]
    public async Task A_finished_handler_can_be_wrapped_in_hooks()
    {
        var log = new List<string>();
        var hooked = new FoundgineHookedIntentHandler(new Handler(log, null, null), new FoundgineIntentBoundaryHooks());
        var result = await hooked.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities), Authenticated);
        Assert.True(result.Succeeded);
    }
}
