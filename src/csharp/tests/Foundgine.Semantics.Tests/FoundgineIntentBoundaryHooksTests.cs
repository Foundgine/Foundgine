using System.Runtime.CompilerServices;
using System.Security.Claims;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FoundgineIntentBoundaryHooksTests
{
    private static readonly ClaimsPrincipal Caller = new(new ClaimsIdentity("test"));
    private static readonly FoundgineIntentRequest Read = new(FoundgineIntentOperation.Capabilities, null, "c-1");

    private sealed class Recorder(List<string> log) : FoundgineIntentBoundaryHooks
    {
        public FoundgineIntentResult? Rejection;
        public bool FailBefore, FailAfter;

        public override Task<FoundgineIntentResult?> BeforeIntentAsync(FoundgineIntentScope scope, CancellationToken ct)
        {
            log.Add("before");
            return FailBefore ? throw new InvalidOperationException("before") : Task.FromResult(Rejection);
        }

        public override Task AfterIntentAsync(FoundgineIntentScope scope, FoundgineIntentResult? result, CancellationToken ct)
        {
            log.Add("after:" + (result?.Outcome.ToString() ?? scope.Failure?.Message));
            return FailAfter ? throw new InvalidOperationException("after") : Task.CompletedTask;
        }

        public override void OnAfterIntentError(FoundgineIntentScope scope, Exception exception) =>
            log.Add("error:" + exception.Message);
    }

    private sealed class Handler(List<string> log, bool fail = false) : IFoundgineIntentHandler
    {
        public Task<FoundgineIntentResult> HandleAsync(FoundgineIntentRequest request, ClaimsPrincipal caller, CancellationToken ct = default)
        {
            log.Add("handle");
            return fail ? throw new InvalidOperationException("boom") : Task.FromResult(FoundgineIntentResult.Success(1));
        }

        public Task<FoundgineIntentResult> HandleMutationAsync(FoundgineMutationIntentRequest request, ClaimsPrincipal caller, CancellationToken ct = default)
        {
            log.Add("mutate");
            return Task.FromResult(FoundgineIntentResult.Success(1));
        }
    }

    private sealed class Dispatcher(List<string> log, Func<Task>? nested = null) : IFoundgineMutationDispatcher
    {
        public async Task<FoundgineIntentResult> DispatchAsync(string json, ClaimsPrincipal caller, string? correlationId, CancellationToken ct = default)
        {
            log.Add("dispatch");
            if (nested is not null) await nested();
            return FoundgineIntentResult.Success(1);
        }
    }

    private sealed class ThrowingDispatcher : IFoundgineMutationDispatcher
    {
        public Task<FoundgineIntentResult> DispatchAsync(string json, ClaimsPrincipal caller, string? correlationId, CancellationToken ct = default) =>
            throw new InvalidOperationException("dispatch failed");
    }

    [Fact]
    public async Task Hooks_surround_a_successful_intent()
    {
        var log = new List<string>();
        var result = await new FoundgineHookedIntentHandler(new Handler(log), new Recorder(log)).HandleAsync(Read, Caller);
        Assert.True(result.Succeeded);
        Assert.Equal("before,handle,after:Succeeded", string.Join(',', log));
    }

    [Fact]
    public async Task Rejection_skips_the_handler_and_still_runs_after()
    {
        var log = new List<string>();
        var hooks = new Recorder(log)
        {
            Rejection = FoundgineIntentResult.Failure(FoundgineIntentOutcome.Forbidden, "rule", "Not allowed.")
        };
        var result = await new FoundgineHookedIntentHandler(new Handler(log), hooks).HandleAsync(Read, Caller);
        Assert.Equal("rule", result.ErrorCode);
        Assert.Equal("before,after:Forbidden", string.Join(',', log));
    }

    [Fact]
    public async Task A_hook_cannot_return_success()
    {
        var log = new List<string>();
        var hooks = new Recorder(log) { Rejection = FoundgineIntentResult.Success(2) };
        var handler = new FoundgineHookedIntentHandler(new Handler(log), hooks);
        await Assert.ThrowsAsync<InvalidOperationException>(() => handler.HandleAsync(Read, Caller));
        Assert.DoesNotContain("handle", log);
    }

    [Theory]
    [InlineData(true, false, "before,after:before")]
    [InlineData(false, true, "before,handle,after:boom")]
    public async Task Failures_are_rethrown_after_the_after_hook(bool failBefore, bool failHandler, string expected)
    {
        var log = new List<string>();
        var handler = new FoundgineHookedIntentHandler(new Handler(log, failHandler), new Recorder(log) { FailBefore = failBefore });
        await Assert.ThrowsAsync<InvalidOperationException>(() => handler.HandleAsync(Read, Caller));
        Assert.Equal(expected, string.Join(',', log));
    }

    [Fact]
    public async Task A_failing_after_hook_keeps_the_committed_result()
    {
        var log = new List<string>();
        var dispatcher = new FoundgineHookedMutationDispatcher(new Dispatcher(log), new Recorder(log) { FailAfter = true });
        var result = await dispatcher.DispatchAsync("{}", Caller, "c-1");
        Assert.True(result.Succeeded);
        Assert.Equal("before,dispatch,after:Succeeded,error:after", string.Join(',', log));
    }

    [Fact]
    public async Task Dispatch_state_is_restored_when_the_inner_dispatcher_throws()
    {
        var log = new List<string>();
        var hooks = new Recorder(log);
        var handler = new FoundgineHookedIntentHandler(new Handler(log), hooks);
        var command = FoundgineMutationIntentRequest.Execute(
            (SemanticMutationRequest)RuntimeHelpers.GetUninitializedObject(typeof(SemanticMutationRequest)));
        var dispatcher = new FoundgineHookedMutationDispatcher(new ThrowingDispatcher(), hooks);

        await Assert.ThrowsAsync<InvalidOperationException>(() => dispatcher.DispatchAsync("{}", Caller, "c-1"));

        // A later direct handler call must not inherit the dispatcher's suppression state.
        log.Clear();
        await handler.HandleMutationAsync(command, Caller);
        Assert.Equal("before,mutate,after:Succeeded", string.Join(',', log));
    }

    [Fact]
    public async Task Unauthenticated_callers_reach_no_hook()
    {
        var log = new List<string>();
        await new FoundgineHookedIntentHandler(new Handler(log), new Recorder(log))
            .HandleAsync(Read, new ClaimsPrincipal(new ClaimsIdentity()));
        Assert.Equal("handle", string.Join(',', log));
    }

    [Fact]
    public async Task A_dispatcher_delegating_to_the_handler_runs_hooks_once()
    {
        var log = new List<string>();
        var hooks = new Recorder(log);
        var handler = new FoundgineHookedIntentHandler(new Handler(log), hooks);
        // The handler never reads the command, so an empty one is enough here.
        var command = FoundgineMutationIntentRequest.Execute(
            (SemanticMutationRequest)RuntimeHelpers.GetUninitializedObject(typeof(SemanticMutationRequest)));
        var dispatcher = new FoundgineHookedMutationDispatcher(
            new Dispatcher(log, () => handler.HandleMutationAsync(command, Caller)), hooks);
        await dispatcher.DispatchAsync("{}", Caller, "c-1");
        Assert.Equal("before,dispatch,mutate,after:Succeeded", string.Join(',', log));

        // Outside a dispatch the same handler call is hooked again.
        log.Clear();
        await handler.HandleMutationAsync(command, Caller);
        Assert.Equal("before,mutate,after:Succeeded", string.Join(',', log));
    }
}
