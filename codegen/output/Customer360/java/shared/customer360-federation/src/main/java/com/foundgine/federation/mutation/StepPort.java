package com.foundgine.federation.mutation;

/** How the saga reaches the owners. Both operations are idempotent for one (mutation, step). */
public interface StepPort {
    /** Writes the row; returns the id of the event it emitted. */
    String apply(String tenant, String mutationId, Step step);

    /** Undoes an applied step, or bars a not-yet-applied one. True when a row was removed. */
    boolean compensate(String tenant, String mutationId, Step step);
}
