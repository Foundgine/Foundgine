package com.foundgine.temporal.worker;

import com.foundgine.core.execution.CancellationTokenSource;
import com.foundgine.extensions.temporal.activities.FoundgineActivityInfo;
import com.foundgine.extensions.temporal.activities.FoundgineDomainMetadataDiscovery;
import com.foundgine.extensions.temporal.activities.FoundgineOperationActivities;
import com.foundgine.extensions.temporal.contracts.FoundgineActivityPolicy;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.workflow.IntentDomainMetadata;
import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import java.util.List;
import java.util.Objects;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import java.util.concurrent.CancellationException;
import java.util.function.BiFunction;

/** Adapter from Temporal activity execution context to the existing Foundgine activity services. */
public final class TemporalFoundgineActivities implements TemporalFoundgineActivityContract {
    private final FoundgineDomainMetadataDiscovery discovery;
    private final FoundgineOperationActivities operations;

    public TemporalFoundgineActivities(FoundgineDomainMetadataDiscovery discovery,
            FoundgineOperationActivities operations) {
        this.discovery = Objects.requireNonNull(discovery, "discovery");
        this.operations = Objects.requireNonNull(operations, "operations");
    }

    @Override public List<IntentDomainMetadata.Document> discoverDomainMetadata(FoundgineActivityPolicy policy) {
        return discovery.discover();
    }

    @Override public FoundgineOperationResult execute(FoundgineOperationRequest request) {
        return inActivity((info, token) -> operations.execute(request, info, token));
    }

    @Override public void executeIntentHook(FoundgineIntentHookRequest request) {
        inActivity((info, token) -> {
            operations.executeIntentHook(request, info, token);
            return null;
        });
    }

    private <T> T inActivity(BiFunction<FoundgineActivityInfo, CancellationToken, T> work) {
        var info = Activity.getExecutionContext().getInfo();
        var temporalCancellation = Activity.getExecutionContext().getCancellationToken();
        var source = new CancellationTokenSource();
        temporalCancellation.getCancellationFuture().whenComplete((ignored, failure) -> source.cancel());
        try {
            var result = work.apply(new FoundgineActivityInfo(info.getWorkflowId(),
                    info.getActivityId(), info.getAttempt()), source.token());
            temporalCancellation.throwIfCancellationRequested();
            return result;
        } catch (com.foundgine.extensions.temporal.activities.FoundgineActivityFailureException failure) {
            if (failure.nonRetryable())
                throw ApplicationFailure.newNonRetryableFailure(failure.getMessage(), failure.errorType());
            throw ApplicationFailure.newFailure(failure.getMessage(), failure.errorType());
        } catch (CancellationException cancelled) {
            // Re-throw Temporal's cancellation exception so the SDK records cancellation, not a retryable failure.
            temporalCancellation.throwIfCancellationRequested();
            throw cancelled;
        } finally {
            source.close();
        }
    }
}
