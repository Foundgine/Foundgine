package com.foundgine.runtime.semantics;

import com.foundgine.core.abstractions.MutationSchema;
import com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.SemanticVersionSet;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;

/** A named semantic release with independent authorization and mutation configuration. */
public record FoundgineModelRegistration(
        String label, SemanticModel model, SemanticVersionSet versions,
        ISemanticAuthorizationPolicy authorizationPolicy, MutationSchema mutationSchema,
        IMutationBatchExecutionProvider mutationProvider) {
    public FoundgineModelRegistration(String label, SemanticModel model, SemanticVersionSet versions) {
        this(label, model, versions, null, null, null);
    }
    public FoundgineModelRegistration(String label, SemanticModel model, SemanticVersionSet versions,
            ISemanticAuthorizationPolicy authorizationPolicy) {
        this(label, model, versions, authorizationPolicy, null, null);
    }
}
