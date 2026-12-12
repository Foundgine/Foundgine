package com.foundgine.runtime;

import com.foundgine.core.execution.CancellationToken;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Runs {@link FoundgineIntentBoundaryHooks} around an application's intent handler. Hand this wrapper to every
 * transport adapter in place of the handler it wraps.
 */
public final class FoundgineHookedIntentHandler<TPrincipal> implements IFoundgineIntentHandler<TPrincipal> {
    private final IFoundgineIntentHandler<TPrincipal> inner;
    private final FoundgineIntentBoundaryHooks<TPrincipal> hooks;

    /** Wraps {@code inner} so every read and mutation runs {@code hooks}; the Java counterpart of {@code AddFoundgineIntentHooks}. */
    public static <TPrincipal> IFoundgineIntentHandler<TPrincipal> wrap(
            IFoundgineIntentHandler<TPrincipal> inner, FoundgineIntentBoundaryHooks<TPrincipal> hooks) {
        return new FoundgineHookedIntentHandler<>(inner, hooks);
    }

    public FoundgineHookedIntentHandler(IFoundgineIntentHandler<TPrincipal> inner,
            FoundgineIntentBoundaryHooks<TPrincipal> hooks) {
        this.inner = Objects.requireNonNull(inner, "inner");
        this.hooks = Objects.requireNonNull(hooks, "hooks");
    }

    @Override
    public CompletionStage<FoundgineIntentResult> handleAsync(
            FoundgineIntentRequest request, TPrincipal caller, CancellationToken cancellationToken) {
        Objects.requireNonNull(request, "request");
        if (caller == null) return inner.handleAsync(request, null, cancellationToken);
        var scope = new FoundgineIntentScope<>(request, null, caller, request.correlationId());
        return run(scope, () -> inner.handleAsync(request, caller, cancellationToken), cancellationToken);
    }

    @Override
    public CompletionStage<FoundgineIntentResult> handleMutationAsync(
            FoundgineMutationIntentRequest request, TPrincipal caller, CancellationToken cancellationToken) {
        Objects.requireNonNull(request, "request");
        if (caller == null) return inner.handleMutationAsync(request, null, cancellationToken);
        var scope = new FoundgineIntentScope<>(null, request, caller, request.correlationId());
        return run(scope, () -> inner.handleMutationAsync(request, caller, cancellationToken), cancellationToken);
    }

    private CompletionStage<FoundgineIntentResult> run(FoundgineIntentScope<TPrincipal> scope,
            Supplier<CompletionStage<FoundgineIntentResult>> intent, CancellationToken cancellationToken) {
        return call(() -> hooks.beforeIntent(scope, cancellationToken))
                .thenCompose(rejection -> {
                    if (rejection == null) return call(intent);
                    if (rejection.succeeded())
                        throw new IllegalStateException("A before-intent hook may return only null or a failure result.");
                    return CompletableFuture.completedFuture(rejection);
                })
                .handle((result, error) -> {
                    var cause = unwrap(error);
                    scope.failure(cause);
                    // NONE: cleanup must run even when the caller has gone away.
                    return call(() -> hooks.afterIntent(scope, result, CancellationToken.NONE))
                            .handle((ignored, afterError) -> {
                                if (afterError != null) hooks.onAfterIntentError(scope, unwrap(afterError));
                                return (Void) null;
                            })
                            .thenCompose(ignored -> cause == null
                                    ? CompletableFuture.completedFuture(result)
                                    : CompletableFuture.<FoundgineIntentResult>failedFuture(cause));
                })
                .thenCompose(stage -> stage);
    }

    /** Turns a synchronous throw into a failed stage, so the after method always runs. */
    private static <T> CompletableFuture<T> call(Supplier<CompletionStage<T>> work) {
        try {
            return work.get().toCompletableFuture();
        } catch (Throwable error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }
}
