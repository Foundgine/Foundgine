package com.foundgine.federation.stitching;

import io.temporal.activity.ActivityInterface;

@ActivityInterface
public interface StitchingActivities {
    /** Asks every owner write API for a snapshot (initial load and reconciliation). */
    void requestSnapshots();

    /** Applies pending owner events to the composite; returns the messages handled. */
    int stitchBatch();

    /** Marks composites that waited longer than completeness.timeout as incomplete; returns how many were written. */
    int checkCompleteness();

    /** Poller relay of the composite's own outbox (off when Debezium captures the outbox). */
    int publishCompositeEvents();
}
