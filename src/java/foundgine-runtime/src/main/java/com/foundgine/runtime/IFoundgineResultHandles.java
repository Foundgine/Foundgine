package com.foundgine.runtime;

import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import java.util.concurrent.CompletionStage;

/** Re-executes a previous read using the caller's fresh security context. A handle is not a credential. */
public interface IFoundgineResultHandles {
    CompletionStage<ExecutionResult> executeByHandleAsync(String handle, SecurityExecutionContext security,
            ExecutionContext context, com.foundgine.core.execution.CancellationToken cancellationToken);
    default CompletionStage<ExecutionResult> executeByHandleAsync(String handle, SecurityExecutionContext security,
            ExecutionContext context) {
        return executeByHandleAsync(handle, security, context, com.foundgine.core.execution.CancellationToken.NONE);
    }
    default CompletionStage<ExecutionResult> executeByHandleAsync(String handle, SecurityExecutionContext security) {
        return executeByHandleAsync(handle, security, null, com.foundgine.core.execution.CancellationToken.NONE);
    }
}
