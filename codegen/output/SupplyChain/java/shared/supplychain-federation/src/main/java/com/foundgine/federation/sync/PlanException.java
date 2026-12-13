package com.foundgine.federation.sync;

/** The sync plan or a request against it is invalid (unknown service or model, missing setting). */
public final class PlanException extends RuntimeException {
    public PlanException(String message) { super(message); }
}
