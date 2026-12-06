package com.foundgine.runtime.semantics;

import com.foundgine.core.abstractions.MutationSchema;
import com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider;
import java.util.Objects;

/** Immutable schema/provider pair owned by one semantic model release. */
public record FoundgineMutationConfiguration(MutationSchema schema, IMutationBatchExecutionProvider provider) {
    public FoundgineMutationConfiguration {
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(provider, "provider");
    }
}
