package com.enterprise.orchestration.plan;

/** Raised by a {@code fail} node. The runtime adapter maps it to the engine's application failure; it is not caught by {@code try}. */
public final class PlanApplicationFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String type;
    private final boolean nonRetryable;
    public PlanApplicationFailure(String type, String message, boolean nonRetryable) {
        super(message);
        this.type = type;
        this.nonRetryable = nonRetryable;
    }
    public String type() { return type; }
    public boolean nonRetryable() { return nonRetryable; }
}
