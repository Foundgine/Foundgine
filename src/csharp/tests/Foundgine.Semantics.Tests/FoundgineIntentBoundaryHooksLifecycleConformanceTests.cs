using System.Runtime.CompilerServices;
using System.Security.Claims;
using System.Text.Json;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>Drives the shared hook lifecycle vectors (src/conformance/intent-hook-lifecycle-scenarios.json).</summary>
public sealed class FoundgineIntentBoundaryHooksLifecycleConformanceTests
{
    private static JsonDocument Fixture()
    {
        const string name = "intent-hook-lifecycle-scenarios.json";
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

    private sealed class Hooks(List<string> log, string before, string after) : FoundgineIntentBoundaryHooks
    {
        public override Task<FoundgineIntentResult?> BeforeIntentAsync(FoundgineIntentScope scope, CancellationToken ct)
        {
            log.Add("before");
            return before switch
            {
                "continue" => Task.FromResult<FoundgineIntentResult?>(null),
                "reject" => Task.FromResult<FoundgineIntentResult?>(
                    FoundgineIntentResult.Failure(FoundgineIntentOutcome.Forbidden, "rule", "Not allowed.")),
                "returnSuccess" => Task.FromResult<FoundgineIntentResult?>(FoundgineIntentResult.Success(2)),
                "throw" => throw new InvalidOperationException("before"),
                _ => throw new InvalidOperationException("Unknown before: " + before),
            };
        }

        public override Task AfterIntentAsync(FoundgineIntentScope scope, FoundgineIntentResult? result, CancellationToken ct)
        {
            log.Add("after:" + (result is null ? scope.Failure!.Message : result.Outcome.ToString().ToLowerInvariant()));
            return after == "throw" ? throw new InvalidOperationException("after") : Task.CompletedTask;
        }

        public override void OnAfterIntentError(FoundgineIntentScope scope, Exception exception) =>
            log.Add("error:" + exception.Message);
    }

    private sealed class Handler(List<string> log, bool fail) : IFoundgineIntentHandler
    {
        public Task<FoundgineIntentResult> HandleAsync(FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken ct = default) => Run();

        public Task<FoundgineIntentResult> HandleMutationAsync(FoundgineMutationIntentRequest request, ClaimsPrincipal caller, CancellationToken ct = default) => Run();

        private Task<FoundgineIntentResult> Run()
        {
            log.Add("handle");
            return fail ? throw new InvalidOperationException("boom") : Task.FromResult(FoundgineIntentResult.Success(1));
        }
    }

    [Theory]
    [MemberData(nameof(Ids))]
    public async Task Scenario_matches_the_shared_lifecycle(string id)
    {
        using var doc = Fixture();
        var s = doc.RootElement.GetProperty("scenarios").EnumerateArray().Single(e => e.GetProperty("id").GetString() == id);
        var log = new List<string>();
        var handler = new FoundgineHookedIntentHandler(
            new Handler(log, s.GetProperty("handler").GetString() == "throw"),
            new Hooks(log, s.GetProperty("before").GetString()!, s.GetProperty("after").GetString()!));
        var caller = s.GetProperty("caller").GetString() == "authenticated"
            ? new ClaimsPrincipal(new ClaimsIdentity("test"))
            : new ClaimsPrincipal(new ClaimsIdentity());

        FoundgineIntentResult? result = null;
        Exception? thrown = null;
        try
        {
            result = s.GetProperty("operation").GetString() == "mutation"
                ? await handler.HandleMutationAsync(FoundgineMutationIntentRequest.Execute(
                    (SemanticMutationRequest)RuntimeHelpers.GetUninitializedObject(typeof(SemanticMutationRequest))), caller)
                : await handler.HandleAsync(new FoundgineIntentRequest(FoundgineIntentOperation.Capabilities, null, "c-1"), caller);
        }
        catch (Exception ex)
        {
            thrown = ex;
        }

        var expect = s.GetProperty("expect");
        Assert.Equal(expect.GetProperty("log").EnumerateArray().Select(e => e.GetString()), log);
        var expectedThrown = expect.GetProperty("thrown");
        if (expectedThrown.ValueKind == JsonValueKind.Null)
        {
            Assert.Null(thrown);
            var expected = expect.GetProperty("result");
            Assert.Equal(expected.GetProperty("outcome").GetString(), result!.Outcome.ToString().ToLowerInvariant());
            var code = expected.GetProperty("errorCode");
            Assert.Equal(code.ValueKind == JsonValueKind.Null ? null : code.GetString(), result.ErrorCode);
        }
        else
        {
            Assert.NotNull(thrown);
            Assert.Equal(expectedThrown.GetString(), thrown!.Message);
        }
    }

    [Fact]
    public void Fixture_covers_both_operations_and_every_hook_branch()
    {
        using var doc = Fixture();
        var scenarios = doc.RootElement.GetProperty("scenarios").EnumerateArray().ToList();
        foreach (var op in new[] { "read", "mutation" })
            Assert.Contains(scenarios, s => s.GetProperty("operation").GetString() == op && s.GetProperty("caller").GetString() == "absent");
        foreach (var before in new[] { "continue", "reject", "returnSuccess", "throw" })
            Assert.Contains(scenarios, s => s.GetProperty("before").GetString() == before);
    }
}
