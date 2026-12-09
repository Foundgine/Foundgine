package com.enterprise.orchestration.plan;

/** An activity or child workflow failed. {@code reason} is the innermost cause message, at most 500 characters. A {@code try} node catches it. */
public final class PlanFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public enum Kind { ACTIVITY, CHILD }
    private final Kind kind;
    private final String type;
    private final String reason;

    public PlanFailure(Kind kind, String type, String reason) {
        super(reason);
        this.kind = kind;
        this.type = type == null ? "" : type;
        this.reason = reason == null ? "" : (reason.length() > 500 ? reason.substring(0, 500) : reason);
    }
    public Kind kind() { return kind; }
    public String type() { return type; }
    public String reason() { return reason; }
}
