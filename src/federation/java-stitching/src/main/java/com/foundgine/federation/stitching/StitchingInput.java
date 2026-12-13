package com.foundgine.federation.stitching;

/** Workflow input (Jackson-serialisable, mutable POJO). Mirrors the C# StitchingInput record. */
public class StitchingInput {
    public int intervalSeconds = 2;
    public int reconcileMinutes = 15;   // services.yaml composition.reconciliation.interval
    public int cyclesPerRun = 100;
    public Long lastReconciledEpochMs;  // null = never loaded: the next cycle is the initial load

    public StitchingInput() {}

    public StitchingInput withLastReconciled(Long epochMs) {
        var next = new StitchingInput();
        next.intervalSeconds = intervalSeconds;
        next.reconcileMinutes = reconcileMinutes;
        next.cyclesPerRun = cyclesPerRun;
        next.lastReconciledEpochMs = epochMs;
        return next;
    }
}
