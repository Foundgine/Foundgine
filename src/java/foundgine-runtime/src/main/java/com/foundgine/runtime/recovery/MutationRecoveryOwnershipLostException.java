package com.foundgine.runtime.recovery;

/**
 * Thrown when a recovery worker can no longer prove it owns recovery of an execution (the lease was not renewed in
 * time, was taken over, or the ledger rejected the renewal). A worker that sees this must not settle the mutation.
 */
public final class MutationRecoveryOwnershipLostException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public MutationRecoveryOwnershipLostException(String reason) {
        super(reason, null, false, false);
    }
}
