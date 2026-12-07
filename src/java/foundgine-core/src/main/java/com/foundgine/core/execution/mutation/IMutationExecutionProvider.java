package com.foundgine.core.execution.mutation;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;

public interface IMutationExecutionProvider {

    MutationResult execute(ProviderMutationPlan plan, ExecutionContext context);

    /** Cancellation-aware execution boundary. */
    default MutationResult execute(
            ProviderMutationPlan plan,
            ExecutionContext context,
            CancellationToken cancellationToken) {
        cancellationToken.throwIfCancellationRequested();
        return execute(plan, context);
    }
}
