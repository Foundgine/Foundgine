package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.semantic.mutation.SemanticMutationKind;
import com.foundgine.core.semantic.mutation.SemanticMutationOperation;
import com.foundgine.core.semantic.mutation.SemanticMutationOperationGraph;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Drives the shared hook lifecycle vectors (src/conformance/intent-hook-lifecycle-scenarios.json). */
class FoundgineIntentBoundaryHooksLifecycleConformanceTest {
    private static JsonNode fixture() throws IOException {
        String dir = System.getProperty("foundgine.conformance.dir");
        File file = new File(dir != null ? dir : "../../conformance", "intent-hook-lifecycle-scenarios.json");
        return new ObjectMapper().readTree(file);
    }

    static Stream<String> ids() throws IOException {
        List<String> ids = new ArrayList<>();
        fixture().get("scenarios").forEach(s -> ids.add(s.get("id").asText()));
        return ids.stream();
    }

    private static final class Hooks extends FoundgineIntentBoundaryHooks<String> {
        private final List<String> log;
        private final String before;
        private final String after;

        Hooks(List<String> log, String before, String after) {
            this.log = log;
            this.before = before;
            this.after = after;
        }

        @Override
        public CompletionStage<FoundgineIntentResult> beforeIntent(
                FoundgineIntentScope<String> scope, CancellationToken token) {
            log.add("before");
            return switch (before) {
                case "continue" -> CompletableFuture.completedFuture(null);
                case "reject" -> CompletableFuture.completedFuture(
                        FoundgineIntentResult.failure(FoundgineIntentOutcome.FORBIDDEN, "rule", "Not allowed."));
                case "returnSuccess" -> CompletableFuture.completedFuture(FoundgineIntentResult.success(2));
                case "throw" -> throw new IllegalStateException("before");
                default -> throw new IllegalStateException("Unknown before: " + before);
            };
        }

        @Override
        public CompletionStage<Void> afterIntent(FoundgineIntentScope<String> scope, FoundgineIntentResult result,
                CancellationToken token) {
            log.add("after:" + (result == null
                    ? scope.failure().getMessage()
                    : result.outcome().name().toLowerCase(Locale.ROOT)));
            return after.equals("throw")
                    ? CompletableFuture.failedFuture(new IllegalStateException("after"))
                    : CompletableFuture.completedFuture(null);
        }

        @Override
        public void onAfterIntentError(FoundgineIntentScope<String> scope, Throwable error) {
            log.add("error:" + error.getMessage());
        }
    }

    private static final class Handler implements IFoundgineIntentHandler<String> {
        private final List<String> log;
        private final boolean fail;

        Handler(List<String> log, boolean fail) {
            this.log = log;
            this.fail = fail;
        }

        @Override
        public CompletionStage<FoundgineIntentResult> handleAsync(
                FoundgineIntentRequest request, String caller, CancellationToken token) {
            return run();
        }

        @Override
        public CompletionStage<FoundgineIntentResult> handleMutationAsync(
                FoundgineMutationIntentRequest request, String caller, CancellationToken token) {
            return run();
        }

        private CompletionStage<FoundgineIntentResult> run() {
            log.add("handle");
            return fail ? CompletableFuture.failedFuture(new IllegalStateException("boom"))
                    : CompletableFuture.completedFuture(FoundgineIntentResult.success(1));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ids")
    void scenarioMatchesTheSharedLifecycle(String id) throws IOException {
        JsonNode scenario = null;
        for (JsonNode s : fixture().get("scenarios")) if (s.get("id").asText().equals(id)) scenario = s;
        assertNotNull(scenario, id);

        List<String> log = new ArrayList<>();
        var handler = new FoundgineHookedIntentHandler<>(
                new Handler(log, scenario.get("handler").asText().equals("throw")),
                new Hooks(log, scenario.get("before").asText(), scenario.get("after").asText()));
        String caller = scenario.get("caller").asText().equals("authenticated") ? "caller" : null;

        FoundgineIntentResult result = null;
        Throwable thrown = null;
        try {
            CompletionStage<FoundgineIntentResult> stage;
            if (scenario.get("operation").asText().equals("mutation")) {
                var mutation = new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(
                        new SemanticMutationOperation(EntityId.create("Command"), SemanticMutationKind.CREATE,
                                List.of(), null, List.of(), List.of(), List.of(), List.of()))));
                stage = handler.handleMutationAsync(FoundgineMutationIntentRequest.execute(mutation), caller);
            } else {
                stage = handler.handleAsync(FoundgineIntentRequest.capabilities(), caller);
            }
            result = stage.toCompletableFuture().join();
        } catch (CompletionException error) {
            thrown = error.getCause();
        }

        JsonNode expect = scenario.get("expect");
        List<String> expectedLog = new ArrayList<>();
        expect.get("log").forEach(entry -> expectedLog.add(entry.asText()));
        assertEquals(expectedLog, log);

        JsonNode expectedThrown = expect.get("thrown");
        if (expectedThrown.isNull()) {
            assertNull(thrown);
            JsonNode expected = expect.get("result");
            assertEquals(expected.get("outcome").asText(), result.outcome().name().toLowerCase(Locale.ROOT));
            JsonNode code = expected.get("errorCode");
            assertEquals(code.isNull() ? null : code.asText(), result.errorCode());
        } else {
            assertNotNull(thrown);
            assertEquals(expectedThrown.asText(), thrown.getMessage());
        }
    }

    @Test
    void fixtureCoversBothOperationsAndEveryHookBranch() throws IOException {
        var scenarios = fixture().get("scenarios");
        for (String op : List.of("read", "mutation")) {
            boolean absent = false;
            for (JsonNode s : scenarios)
                if (s.get("operation").asText().equals(op) && s.get("caller").asText().equals("absent")) absent = true;
            assertTrue(absent, op);
        }
        for (String before : List.of("continue", "reject", "returnSuccess", "throw")) {
            boolean found = false;
            for (JsonNode s : scenarios) if (s.get("before").asText().equals(before)) found = true;
            assertTrue(found, before);
        }
    }
}
