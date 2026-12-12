package com.foundgine.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.semantic.intent.ReadIntent;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Template for an application's {@link IFoundgineIntentHandler}. It owns everything that is the same in every domain
 * API (the absent-caller check, the operation switch, cancellation and the mapping of failures to transport-neutral
 * results) so an application supplies only what is its own: how to resolve its caller, what the three read operations
 * return and, optionally, how mutations run.
 *
 * <p>Failures never leak exception text: the default {@link #classify} answers with fixed, caller-safe messages.
 * Override it to map domain exceptions (for example to {@link FoundgineIntentOutcome#FORBIDDEN}) and call
 * {@code super.classify} for everything else. Wrap the finished handler in {@link FoundgineHookedIntentHandler} to add
 * before and after logic.
 *
 * @param <TPrincipal> the principal type the host supplies to the transport adapters
 * @param <TCaller> the application's own caller type, resolved from the principal
 */
public abstract class FoundgineIntentHandlerBase<TPrincipal, TCaller> implements IFoundgineIntentHandler<TPrincipal> {

    /** Maps the host principal to the application's caller. Throw to reject the caller. */
    protected abstract TCaller resolveCaller(TPrincipal principal);

    /** Runs a read intent. */
    protected abstract CompletionStage<Object> execute(
            TCaller caller, ReadIntent intent, FoundgineIntentRequest request, CancellationToken cancellationToken);

    /** Plans a read intent without executing it. */
    protected abstract Object explain(TCaller caller, ReadIntent intent, FoundgineIntentRequest request);

    /** Describes what the caller may discover. */
    protected abstract Object capabilities(TCaller caller, FoundgineIntentRequest request);

    /** Whether {@link #mutate} is implemented. Writes stay off (fail closed) until this returns true. */
    protected boolean supportsMutations() {
        return false;
    }

    /** Runs a mutation command. Called only when {@link #supportsMutations()} is true. */
    protected CompletionStage<Object> mutate(
            TCaller caller, FoundgineMutationIntentRequest request, CancellationToken cancellationToken) {
        throw new UnsupportedOperationException("Mutations are not implemented.");
    }

    /**
     * Turns a failure (already unwrapped from completion wrappers) into a result that is safe to show the caller. The
     * default maps {@link SecurityException} to UNAUTHENTICATED, {@link IllegalArgumentException},
     * {@link JsonProcessingException} and {@link DateTimeParseException} to INVALID_INTENT, {@link TimeoutException} to TIMEOUT and anything else to
     * FAILED.
     */
    protected FoundgineIntentResult classify(Throwable error) {
        if (error instanceof SecurityException) return unauthenticated();
        if (error instanceof IllegalArgumentException || error instanceof JsonProcessingException
                || error instanceof DateTimeParseException)
            return FoundgineIntentResult.failure(
                    FoundgineIntentOutcome.INVALID_INTENT, "invalid_intent", "The intent is invalid.");
        if (error instanceof TimeoutException)
            return FoundgineIntentResult.failure(
                    FoundgineIntentOutcome.TIMEOUT, "timeout", "The intent did not finish in time.");
        return FoundgineIntentResult.failure(
                FoundgineIntentOutcome.FAILED, "failed", "The intent could not be completed.");
    }

    @Override
    public final CompletionStage<FoundgineIntentResult> handleAsync(
            FoundgineIntentRequest request, TPrincipal caller, CancellationToken cancellationToken) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(cancellationToken, "cancellationToken");
        if (caller == null) return CompletableFuture.completedFuture(unauthenticated());
        return guarded(() -> {
            cancellationToken.throwIfCancellationRequested();
            TCaller resolved = resolveCaller(caller);
            return switch (request.operation()) {
                case EXECUTE -> execute(resolved, request.intent(), request, cancellationToken);
                case EXPLAIN -> CompletableFuture.completedFuture(explain(resolved, request.intent(), request));
                case CAPABILITIES -> CompletableFuture.completedFuture(capabilities(resolved, request));
            };
        });
    }

    @Override
    public final CompletionStage<FoundgineIntentResult> handleMutationAsync(
            FoundgineMutationIntentRequest request, TPrincipal caller, CancellationToken cancellationToken) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(cancellationToken, "cancellationToken");
        if (caller == null) return CompletableFuture.completedFuture(unauthenticated());
        if (!supportsMutations())
            return CompletableFuture.completedFuture(FoundgineIntentResult.failure(
                    FoundgineIntentOutcome.FORBIDDEN, "mutation_not_supported",
                    "This application intent boundary does not expose mutations."));
        return guarded(() -> {
            cancellationToken.throwIfCancellationRequested();
            return mutate(resolveCaller(caller), request, cancellationToken);
        });
    }

    @FunctionalInterface
    private interface Work {
        CompletionStage<Object> run() throws Exception;
    }

    /**
     * A synchronous throw, a null stage and an asynchronous failure are classified the same way; cancellation and
     * {@link Error}s propagate.
     */
    private CompletionStage<FoundgineIntentResult> guarded(Work work) {
        CompletionStage<Object> stage;
        try {
            stage = Objects.requireNonNull(work.run(), "The handler returned no result stage.");
        } catch (Exception error) {
            // Errors (out of memory, stack overflow) are not failures of the intent and propagate.
            return settle(null, error);
        }
        return stage.handle(this::settle).thenCompose(next -> next);
    }

    private CompletionStage<FoundgineIntentResult> settle(Object data, Throwable error) {
        if (error == null) return CompletableFuture.completedFuture(FoundgineIntentResult.success(data));
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null)
            cause = cause.getCause();
        if (cause instanceof CancellationException) return CompletableFuture.failedFuture(cause);
        return CompletableFuture.completedFuture(classify(cause));
    }

    private static FoundgineIntentResult unauthenticated() {
        return FoundgineIntentResult.failure(
                FoundgineIntentOutcome.UNAUTHENTICATED, "unauthenticated", "An authenticated caller is required.");
    }
}
