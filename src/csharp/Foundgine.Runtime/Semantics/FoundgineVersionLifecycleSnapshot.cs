namespace Foundgine.Runtime.Semantics;

/// <summary>Authoritative lifecycle view returned by a lifecycle coordinator.</summary>
public sealed record FoundgineVersionLifecycleSnapshot(
    FoundgineModelLifecycleState State, long FencingEpoch, int ActiveLeaseCount);
