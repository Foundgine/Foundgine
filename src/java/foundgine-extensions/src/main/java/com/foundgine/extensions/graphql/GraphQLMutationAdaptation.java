package com.foundgine.extensions.graphql;

import com.foundgine.core.semantic.planning.mutation.NestedMutationIntent;

public record GraphQLMutationAdaptation(NestedMutationIntent intent, GraphQLMutationResultShape resultShape) {
    public GraphQLMutationResultShape result() {
        return resultShape;
    }
}
