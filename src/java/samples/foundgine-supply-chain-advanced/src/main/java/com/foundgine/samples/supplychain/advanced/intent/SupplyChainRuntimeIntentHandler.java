package com.foundgine.samples.supplychain.advanced.intent;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionContextKeys;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.runtime.FoundgineIntentHandlerBase;
import com.foundgine.runtime.FoundgineIntentOutcome;
import com.foundgine.runtime.FoundgineIntentRequest;
import com.foundgine.runtime.FoundgineIntentResult;
import com.foundgine.runtime.FoundgineMutationIntentRequest;
import com.foundgine.runtime.IFoundgineMutations;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Shared runtime intent boundary used by the Advanced sample's HTTP, MCP and GraphQL adapters. The absent-caller
 * check, cancellation, the operation switch and fail-closed mutations come from {@link FoundgineIntentHandlerBase};
 * this class supplies only what is the sample's own.
 */
public final class SupplyChainRuntimeIntentHandler
        extends FoundgineIntentHandlerBase<IntentCaller, IntentCaller> {
    private final SupplyChainIntentService service;
    private final Function<IntentCaller, IFoundgineMutations> mutationsForCaller;

    public SupplyChainRuntimeIntentHandler(SupplyChainIntentService service) {
        this(service, null);
    }

    /** Creates a unified read/write boundary; mutation engines are resolved from trusted caller context. */
    public SupplyChainRuntimeIntentHandler(
            SupplyChainIntentService service,
            Function<IntentCaller, IFoundgineMutations> mutationsForCaller) {
        this.service = Objects.requireNonNull(service, "service");
        this.mutationsForCaller = mutationsForCaller;
    }

    /** The host already supplies the trusted, resolved caller. */
    @Override
    protected IntentCaller resolveCaller(IntentCaller principal) {
        return principal;
    }

    @Override
    protected CompletionStage<Object> execute(
            IntentCaller caller, ReadIntent intent, FoundgineIntentRequest request, CancellationToken cancellationToken) {
        return service.execute(caller, intent, cancellationToken, request.correlationId())
                .thenApply(data -> (Object) data);
    }

    @Override
    protected Object explain(IntentCaller caller, ReadIntent intent, FoundgineIntentRequest request) {
        return service.explain(caller, intent);
    }

    @Override
    protected Object capabilities(IntentCaller caller, FoundgineIntentRequest request) {
        return service.capabilities(caller);
    }

    /** Writes stay off unless the application supplied a mutation engine factory. */
    @Override
    protected boolean supportsMutations() {
        return mutationsForCaller != null;
    }

    @Override
    protected CompletionStage<Object> mutate(
            IntentCaller caller, FoundgineMutationIntentRequest request, CancellationToken cancellationToken) {
        ExecutionContext executionContext = request.correlationId() == null || request.correlationId().isBlank()
                ? ExecutionContext.EMPTY
                : new ExecutionContext(Map.of(ExecutionContextKeys.CORRELATION_ID, request.correlationId()));
        IFoundgineMutations mutations = Objects.requireNonNull(mutationsForCaller.apply(caller), "mutation engine");
        return switch (request.operation()) {
            case DRY_RUN -> CompletableFuture.<Object>completedFuture(
                    mutations.dryRun(request.mutation(), request.correlationId()));
            case APPROVE -> CompletableFuture.<Object>completedFuture(
                    mutations.approve(request.mutation(), caller.tenantId() + ":" + caller.role().name(),
                            request.correlationId()));
            case EXECUTE -> mutations.executeAsync(request.mutation(), executionContext, cancellationToken)
                    .thenApply(result -> (Object) result);
            case EXECUTE_APPROVED -> mutations.executeApprovedAsync(request.approval(), executionContext, cancellationToken)
                    .thenApply(result -> (Object) result);
        };
    }

    /** The service classifies with the statuses of the sample's wire format; the shared contract is neutral. */
    @Override
    protected FoundgineIntentResult classify(Throwable error) {
        var failure = SupplyChainIntentService.failure(error);
        FoundgineIntentOutcome outcome = switch (failure.status()) {
            case 400 -> FoundgineIntentOutcome.INVALID_INTENT;
            case 403 -> FoundgineIntentOutcome.FORBIDDEN;
            case 504 -> FoundgineIntentOutcome.TIMEOUT;
            default -> FoundgineIntentOutcome.FAILED;
        };
        return FoundgineIntentResult.failure(outcome, failure.type(), failure.message());
    }
}
