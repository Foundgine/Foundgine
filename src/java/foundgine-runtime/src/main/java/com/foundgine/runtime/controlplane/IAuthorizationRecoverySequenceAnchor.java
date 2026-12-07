package com.foundgine.runtime.controlplane;

import com.foundgine.core.execution.CancellationToken;

import java.util.concurrent.CompletionStage;

/**
 * <p>Durable monotonic anchor for recovery checkpoints. In production this must be backed by
 * storage whose rollback/fork guarantees are stronger than the PostgreSQL database being protected
 * (for example a managed KMS/HSM, append-only ledger, or independent control plane).
 */
public interface IAuthorizationRecoverySequenceAnchor {
    CompletionStage<Long> readAsync(CancellationToken cancellationToken);

    default CompletionStage<Long> readAsync() {
        return readAsync(CancellationToken.NONE);
    }

    CompletionStage<Boolean> advanceAsync(long sequence, CancellationToken cancellationToken);

    default CompletionStage<Boolean> advanceAsync(long sequence) {
        return advanceAsync(sequence, CancellationToken.NONE);
    }
}
