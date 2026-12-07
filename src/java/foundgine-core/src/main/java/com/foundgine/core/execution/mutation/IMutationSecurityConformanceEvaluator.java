package com.foundgine.core.execution.mutation;

/**
 * <p>Provider-specific evaluation of the actual mutation execution representation. Implementations
 * must report only guarantees they can establish for their concrete execution path.
 */
public interface IMutationSecurityConformanceEvaluator {
    MutationSecurityConformanceResult evaluate(ExecutionMutationIR ir);
}
