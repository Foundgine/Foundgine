namespace Foundgine.Runtime.Semantics;

/// <summary>Resolves isolated execution engines and controls model-release admission.</summary>
public interface IFoundgineVersionedRuntimeCatalog
{
    /// <summary>Resolves an active release. Retiring and retired releases fail closed.</summary>
    Foundgine.Runtime.IFoundgine Get(string label);
    Foundgine.Runtime.IFoundgine GetDefault();

    /// <summary>Acquires an execution lease. Dispose it when the request or mutation finishes.</summary>
    FoundgineVersionedRuntimeLease Acquire(string label);
    FoundgineVersionedRuntimeLease AcquireDefault();

    /// <summary>Returns the number of currently held execution leases for a release.</summary>
    int GetInFlightCount(string label);

    /// <summary>Returns the lifecycle state of a registered release.</summary>
    FoundgineModelLifecycleState GetLifecycleState(string label);

    /// <summary>Stops admitting new resolutions while allowing existing engine references to finish.</summary>
    void BeginRetirement(string label);

    /// <summary>Completes retirement only after all acquired executions have drained.</summary>
    void CompleteRetirement(string label);

    /// <summary>Registers version-owned dependent-resource cleanup, invoked after local leases drain.</summary>
    void RegisterRetirementCleanup(Action<string> cleanup);
}
