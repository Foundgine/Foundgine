package com.enterprise.orchestration.plan;

/** The plan or its data violates the execution contract (a bug in the plan or contract, never a business failure). */
public final class PlanError extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public PlanError(String message) { super(message); }
}
