namespace Foundgine.Runtime.Semantics;

/// <summary>Resolves mutation engines whose schema, policy, and provider are bound to one model release.</summary>
public interface IFoundgineVersionedMutationCatalog
{
    Foundgine.Runtime.IFoundgineMutations Get(string label);
    Foundgine.Runtime.IFoundgineMutations GetDefault();

    /// <summary>Acquires a mutation engine while holding a lifecycle lease through execution.</summary>
    FoundgineVersionedMutationLease Acquire(string label);
    FoundgineVersionedMutationLease AcquireDefault();
}
