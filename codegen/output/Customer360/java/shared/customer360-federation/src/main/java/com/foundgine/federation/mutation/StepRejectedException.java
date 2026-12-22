package com.foundgine.federation.mutation;

/** The owner refused the request (4xx). Retrying cannot help, so the saga compensates. */
public class StepRejectedException extends RuntimeException {
    public StepRejectedException(String message) { super(message); }
}
