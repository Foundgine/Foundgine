package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgineMutations;

/** Resolves mutation engines bound to one active model release. */
public interface IFoundgineVersionedMutationCatalog {
    IFoundgineMutations get(String label);
    IFoundgineMutations getDefault();

    /** Acquires a mutation engine while holding lifecycle admission through execution. */
    FoundgineVersionedMutationLease acquire(String label);
    FoundgineVersionedMutationLease acquireDefault();
}
