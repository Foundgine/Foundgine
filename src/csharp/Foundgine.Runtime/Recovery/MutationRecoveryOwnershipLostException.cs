namespace Foundgine.Runtime.Recovery;

/// <summary>
/// Thrown when a recovery worker can no longer prove it owns recovery of an execution (the lease was not renewed in
/// time, was taken over, or the ledger rejected the renewal). A worker that sees this must not settle the mutation.
/// </summary>
public sealed class MutationRecoveryOwnershipLostException(string reason) : Exception(reason);
