package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.semantic.mutation.SemanticMutationKind;
import com.foundgine.core.semantic.mutation.SemanticMutationOperation;
import com.foundgine.core.semantic.mutation.SemanticMutationOperationGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;

class FoundgineIntentBoundaryHooksTest {
    private final List<String> log = new ArrayList<>();

    private final class Recorder extends FoundgineIntentBoundaryHooks<String> {
        FoundgineIntentResult rejection;
        boolean failBefore, failAfter;

        @Override
        public CompletionStage<FoundgineIntentResult> beforeIntent(
                FoundgineIntentScope<String> scope, CancellationToken token) {
            log.add("before");
            if (failBefore) throw new IllegalStateException("before");
            return CompletableFuture.completedFuture(rejection);
        }

        @Override
        public CompletionStage<Void> afterIntent(FoundgineIntentScope<String> scope, FoundgineIntentResult result,
                CancellationToken token) {
            log.add("after:" + (result != null ? result.outcome().name() : scope.failure().getMessage()));
            return failAfter ? CompletableFuture.failedFuture(new IllegalStateException("after"))
                    : CompletableFuture.completedFuture(null);
        }

        @Override
        public void onAfterIntentError(FoundgineIntentScope<String> scope, Throwable error) {
            log.add("error:" + error.getMessage());
        }
    }

    private IFoundgineIntentHandler<String> handler(boolean fail) {
        return (request, caller, token) -> {
            log.add("handle");
            return fail ? CompletableFuture.failedFuture(new IllegalStateException("boom"))
                    : CompletableFuture.completedFuture(FoundgineIntentResult.success(1));
        };
    }

    private FoundgineIntentResult run(boolean failHandler, Recorder hooks, String caller) {
        return new FoundgineHookedIntentHandler<>(handler(failHandler), hooks)
                .handleAsync(FoundgineIntentRequest.capabilities(), caller).toCompletableFuture().join();
    }

    @Test
    void hooksSurroundASuccessfulIntent() {
        assertTrue(run(false, new Recorder(), "caller").succeeded());
        assertEquals(List.of("before", "handle", "after:SUCCEEDED"), log);
    }

    @Test
    void wrapHooksBothReadsAndMutationsLikeTheConstructor() {
        var wrapped = FoundgineHookedIntentHandler.wrap(handler(false), new Recorder());
        assertTrue(wrapped.handleAsync(FoundgineIntentRequest.capabilities(), "caller")
                .toCompletableFuture().join().succeeded());
        assertEquals(List.of("before", "handle", "after:SUCCEEDED"), log);
        assertThrows(NullPointerException.class, () -> FoundgineHookedIntentHandler.wrap(null, new Recorder()));
    }

    @Test
    void rejectionSkipsTheHandlerAndStillRunsAfter() {
        var hooks = new Recorder();
        hooks.rejection = FoundgineIntentResult.failure(FoundgineIntentOutcome.FORBIDDEN, "rule", "Not allowed.");
        assertEquals("rule", run(false, hooks, "caller").errorCode());
        assertEquals(List.of("before", "after:FORBIDDEN"), log);
    }

    @Test
    void aHookCannotReturnSuccess() {
        var hooks = new Recorder();
        hooks.rejection = FoundgineIntentResult.success(2);
        var error = assertThrows(CompletionException.class, () -> run(false, hooks, "caller"));
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertFalse(log.contains("handle"));
    }

    @Test
    void aThrowingBeforeHookIsRethrownAfterTheAfterHook() {
        var hooks = new Recorder();
        hooks.failBefore = true;
        var error = assertThrows(CompletionException.class, () -> run(false, hooks, "caller"));
        assertEquals("before", error.getCause().getMessage());
        assertEquals(List.of("before", "after:before"), log);
    }

    @Test
    void aFailedIntentIsRethrownAfterTheAfterHook() {
        var error = assertThrows(CompletionException.class, () -> run(true, new Recorder(), "caller"));
        assertEquals("boom", error.getCause().getMessage());
        assertEquals(List.of("before", "handle", "after:boom"), log);
    }

    @Test
    void aFailingAfterHookKeepsTheCommittedResult() {
        var hooks = new Recorder();
        hooks.failAfter = true;
        assertTrue(run(false, hooks, "caller").succeeded());
        assertEquals(List.of("before", "handle", "after:SUCCEEDED", "error:after"), log);
    }

    @Test
    void anAbsentCallerReachesNoHook() {
        run(false, new Recorder(), null);
        assertEquals(List.of("handle"), log);
    }

    @Test
    void mutationsAreHooked() {
        var mutation = new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(
                new SemanticMutationOperation(EntityId.create("Command"), SemanticMutationKind.CREATE,
                        List.of(), null, List.of(), List.of(), List.of(), List.of()))));
        var result = new FoundgineHookedIntentHandler<>(handler(false), new Recorder())
                .handleMutationAsync(FoundgineMutationIntentRequest.execute(mutation), "caller")
                .toCompletableFuture().join();
        assertEquals("mutation_not_supported", result.errorCode());
        assertEquals(List.of("before", "after:FORBIDDEN"), log);
    }
}
