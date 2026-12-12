package com.foundgine.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.CancellationTokenSource;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.core.semantic.mutation.SemanticMutationKind;
import com.foundgine.core.semantic.mutation.SemanticMutationOperation;
import com.foundgine.core.semantic.mutation.SemanticMutationOperationGraph;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Drives the shared base handler vectors (src/conformance/intent-handler-base-scenarios.json) and the Java specifics. */
class FoundgineIntentHandlerBaseTest {
    private static JsonNode fixture() throws IOException {
        String dir = System.getProperty("foundgine.conformance.dir");
        return new ObjectMapper().readTree(
                new File(dir != null ? dir : "../../conformance", "intent-handler-base-scenarios.json"));
    }

    static Stream<String> ids() throws IOException {
        List<String> ids = new ArrayList<>();
        fixture().get("scenarios").forEach(s -> ids.add(s.get("id").asText()));
        return ids.stream();
    }

    private static final ReadIntent INTENT = new ReadIntent("Customer", List.of());

    private static FoundgineMutationIntentRequest mutation() {
        return FoundgineMutationIntentRequest.execute(new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(
                new SemanticMutationOperation(EntityId.create("Command"), SemanticMutationKind.CREATE,
                        List.of(), null, List.of(), List.of(), List.of(), List.of())))));
    }

    private static final Throwable NULL_RESULT = new Throwable("the handler returns no result");

    private static Throwable failure(String kind) {
        return switch (kind) {
            case "nullResult" -> NULL_RESULT;
            case "parse" -> new java.time.format.DateTimeParseException("secret", "secret", 0);
            case "unauthorized" -> new SecurityException("secret");
            case "invalid" -> new IllegalArgumentException("secret");
            case "timeout" -> new TimeoutException("secret");
            case "other" -> new IllegalStateException("secret");
            default -> throw new IllegalStateException("Unknown failure " + kind);
        };
    }

    private static final class Handler extends FoundgineIntentHandlerBase<String, String> {
        private final List<String> log;
        private final String failAt;
        private final Throwable failure;
        private final boolean mutations;
        private final boolean async;

        Handler(List<String> log, String failAt, Throwable failure, boolean mutations, boolean async) {
            this.log = log;
            this.failAt = failAt;
            this.failure = failure;
            this.mutations = mutations;
            this.async = async;
        }

        private void step(String name, String stage) {
            log.add(name);
            if (stage.equals(failAt) && failure != null) sneaky(failure);
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneaky(Throwable error) throws T {
            throw (T) error;
        }

        private CompletionStage<Object> result(String name, String stage, String data) {
            if (stage.equals(failAt) && failure == NULL_RESULT) {
                log.add(name);
                return null;
            }
            if (!async) {
                step(name, stage);
                return CompletableFuture.completedFuture(data);
            }
            log.add(name);
            return stage.equals(failAt) && failure != null
                    ? CompletableFuture.failedFuture(failure) : CompletableFuture.completedFuture(data);
        }

        @Override protected boolean supportsMutations() { return mutations; }

        @Override protected String resolveCaller(String principal) {
            step("resolve", "resolver");
            return "caller";
        }

        @Override protected CompletionStage<Object> execute(String c, ReadIntent i, FoundgineIntentRequest r, CancellationToken t) {
            return result("execute", "operation", "execute");
        }

        @Override protected Object explain(String c, ReadIntent i, FoundgineIntentRequest r) {
            step("explain", "operation");
            return "explain";
        }

        @Override protected Object capabilities(String c, FoundgineIntentRequest r) {
            step("capabilities", "operation");
            return "capabilities";
        }

        @Override protected CompletionStage<Object> mutate(String c, FoundgineMutationIntentRequest r, CancellationToken t) {
            return result("mutate", "operation", "mutation");
        }
    }

    private static String text(JsonNode node) {
        return node.isNull() ? null : node.asText();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ids")
    void scenarioMatchesTheSharedContract(String id) throws IOException {
        JsonNode s = null;
        for (JsonNode candidate : fixture().get("scenarios")) if (candidate.get("id").asText().equals(id)) s = candidate;
        assertNotNull(s, id);
        for (boolean async : new boolean[] {false, true}) {
            List<String> log = new ArrayList<>();
            var failureKind = text(s.get("failure"));
            var handler = new Handler(log, text(s.get("failAt")),
                    failureKind == null ? null : failure(failureKind), s.get("supportsMutations").asBoolean(), async);
            String caller = s.get("caller").asText().equals("authenticated") ? "caller" : null;
            String operation = s.get("operation").asText();

            FoundgineIntentResult result = switch (operation) {
                case "mutation" -> handler.handleMutationAsync(mutation(), caller).toCompletableFuture().join();
                case "execute" -> handler.handleAsync(FoundgineIntentRequest.execute(INTENT), caller).toCompletableFuture().join();
                case "explain" -> handler.handleAsync(FoundgineIntentRequest.explain(INTENT), caller).toCompletableFuture().join();
                default -> handler.handleAsync(FoundgineIntentRequest.capabilities(), caller).toCompletableFuture().join();
            };

            JsonNode expect = s.get("expect");
            List<String> calls = new ArrayList<>();
            expect.get("calls").forEach(c -> calls.add(c.asText()));
            String label = id + (async ? " (async)" : " (sync)");
            assertEquals(calls, log, label);
            assertEquals(expect.get("outcome").asText().toLowerCase(Locale.ROOT),
                    result.outcome().name().replace("_", "").toLowerCase(Locale.ROOT), label);
            assertEquals(text(expect.get("errorCode")), result.errorCode(), label);
            assertEquals(text(expect.get("message")), result.errorMessage(), label);
            assertEquals(text(expect.get("data")), result.data(), label);
            assertFalse(String.valueOf(result.errorMessage()).contains("secret"), label);
        }
    }

    @Test
    void cancellationPropagatesInsteadOfBecomingAResult() {
        var source = new CancellationTokenSource();
        source.cancel();
        var stage = new Handler(new ArrayList<>(), null, null, true, false)
                .handleAsync(FoundgineIntentRequest.capabilities(), "caller", source.token());
        assertInstanceOf(CancellationException.class, joinFailure(stage));
    }

    private static Throwable joinFailure(CompletionStage<?> stage) {
        var error = assertThrows(RuntimeException.class, () -> stage.toCompletableFuture().join());
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    @Test
    void anAsynchronousCancellationAlsoPropagates() {
        var handler = new Handler(new ArrayList<>(), "operation", new CancellationException("stop"), true, true);
        var stage = handler.handleAsync(FoundgineIntentRequest.execute(INTENT), "caller");
        assertInstanceOf(CancellationException.class, joinFailure(stage));
    }

    /** A domain failure. An {@link Error} would propagate by design, so this is an ordinary exception. */
    private static final class PolicyException extends RuntimeException {
        PolicyException() { super("policy"); }
    }

    private static final class Forbidding extends FoundgineIntentHandlerBase<String, String> {
        @Override protected String resolveCaller(String principal) { return principal; }
        @Override protected CompletionStage<Object> execute(String c, ReadIntent i, FoundgineIntentRequest r, CancellationToken t) {
            throw new UnsupportedOperationException();
        }
        @Override protected Object explain(String c, ReadIntent i, FoundgineIntentRequest r) { throw new UnsupportedOperationException(); }
        @Override protected Object capabilities(String c, FoundgineIntentRequest r) { throw new PolicyException(); }

        @Override protected FoundgineIntentResult classify(Throwable error) {
            return error instanceof PolicyException
                    ? FoundgineIntentResult.failure(FoundgineIntentOutcome.FORBIDDEN, "policy", "Not allowed.")
                    : super.classify(error);
        }
    }

    @Test
    void classifyCanBeOverriddenForDomainFailuresAndFallsBackToTheDefault() {
        var handler = new Forbidding();
        var forbidden = handler.handleAsync(FoundgineIntentRequest.capabilities(), "caller").toCompletableFuture().join();
        assertEquals("policy", forbidden.errorCode());
        assertEquals(FoundgineIntentOutcome.FORBIDDEN, forbidden.outcome());
        var other = handler.handleAsync(FoundgineIntentRequest.execute(INTENT), "caller").toCompletableFuture().join();
        assertEquals("failed", other.errorCode());
    }

    @Test
    void aFinishedHandlerCanBeWrappedInHooks() {
        var hooked = new FoundgineHookedIntentHandler<>(new Forbidding(), new FoundgineIntentBoundaryHooks<String>());
        var result = hooked.handleAsync(FoundgineIntentRequest.capabilities(), "caller").toCompletableFuture().join();
        assertEquals("policy", result.errorCode());
    }
}
