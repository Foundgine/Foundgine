package com.foundgine.runtime.semantics;

/** Authoritative lifecycle view returned by a lifecycle coordinator. */
public record FoundgineVersionLifecycleSnapshot(FoundgineModelLifecycleState state, long fencingEpoch, int activeLeaseCount) {}
