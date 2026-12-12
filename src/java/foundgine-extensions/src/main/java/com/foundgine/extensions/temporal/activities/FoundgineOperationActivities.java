package com.foundgine.extensions.temporal.activities;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.extensions.temporal.observability.FoundgineTemporalDiagnostics;
import com.foundgine.extensions.temporal.security.FoundgineTemporalSecurityScope;
import com.foundgine.extensions.temporal.security.IFoundgineTemporalSecurityContextFactory;
import java.util.List;
import java.util.Objects;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookContext;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;

/** The single activity behind every step: resolves the named operation and runs it under a worker-minted context. */
public final class FoundgineOperationActivities {
    public static final String ACTIVITY_NAME = "foundgine.operation.execute";
    public static final String HOOK_ACTIVITY_NAME = "foundgine.intent.hook";

    private final List<IFoundgineTemporalOperation> operations;
    private final IFoundgineTemporalSecurityContextFactory securityFactory;
    private final FoundgineTemporalSecurityScope securityScope = new FoundgineTemporalSecurityScope();

    private final FoundgineIntentHooks hooks;

    public FoundgineOperationActivities(List<IFoundgineTemporalOperation> operations,
            IFoundgineTemporalSecurityContextFactory securityFactory) {
        this(operations, securityFactory, new FoundgineIntentHooks());
    }

    public FoundgineOperationActivities(List<IFoundgineTemporalOperation> operations,
            IFoundgineTemporalSecurityContextFactory securityFactory, FoundgineIntentHooks hooks) {
        this.hooks = Objects.requireNonNull(hooks, "hooks");
        this.operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
        this.securityFactory = Objects.requireNonNull(securityFactory, "securityFactory");
    }

    /** The provider Foundgine services inside an operation should use (bound to the activity thread). */
    public FoundgineTemporalSecurityScope securityProvider() { return securityScope; }

    public FoundgineOperationResult execute(FoundgineOperationRequest request, FoundgineActivityInfo info,
            CancellationToken token) {
        var operation = operations.stream().filter(o -> request.operation().equals(o.name())).findFirst()
                .orElseThrow(() -> new FoundgineActivityFailureException("No Foundgine operation named '"
                        + request.operation() + "' is registered on this worker.", null, "OperationNotRegistered", true));
        FoundgineTemporalDiagnostics.recordOperation(request.operation(), request.compensation());
        return secured(request.tenantId(), request.initiator(), token, () -> operation.execute(
                new FoundgineOperationContext(request.tenantId(), request.initiator(), request.correlationId(),
                        request.payloadJson(), request.outputs(), info.workflowId() + ":" + info.activityId(),
                        request.compensation(), info.attempt(), request.integration(), request.grounding(),
                        request.federation()), token));
    }

    public void executeIntentHook(FoundgineIntentHookRequest request, FoundgineActivityInfo info,
            CancellationToken token) {
        var input = request.input();
        var context = new FoundgineIntentHookContext(request.phase(), input, request.outputs(),
                request.completedSteps(), request.compensatedSteps(), request.domainMetadata(), request.outcome(),
                request.failure(), info.workflowId() + ":" + info.activityId(), info.attempt());
        secured(input.tenantId(), input.initiator(), token, () -> {
            if (FoundgineIntentHookContext.BEFORE.equals(request.phase())) hooks.beforeIntent(context, token);
            else hooks.afterIntent(context, token);
            return null;
        });
    }

    private <T> T secured(String tenantId, String initiator, CancellationToken token, Callable<T> work) {
        try {
            var first = securityFactory.create(tenantId, initiator, token);
            // each Foundgine call inside the work needs its own single-use warrant
            securityScope.set(first, () -> securityFactory.create(tenantId, initiator, token));
            return work.call();
        } catch (FoundgineActivityFailureException | CancellationException ex) {
            throw ex;
        } catch (FoundgineNonRetryableOperationException ex) {
            throw new FoundgineActivityFailureException(ex.getMessage(), ex, "OperationRejected", true);
        } catch (SecurityException ex) {
            // authorization failures are deterministic; retrying cannot fix them
            throw new FoundgineActivityFailureException(ex.getMessage(), ex, "Unauthorized", true);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RuntimeException(ex.getMessage(), ex);
        } finally {
            securityScope.clear();
        }
    }
}
