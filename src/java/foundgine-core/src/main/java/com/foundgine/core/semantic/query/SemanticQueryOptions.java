package com.foundgine.core.semantic.query;

import java.util.*;

public record SemanticQueryOptions(
        SemanticFilterExpression filter,
        List<SemanticOrderTerm> order,
        Integer limit,
        Integer offset,
        String after,
        List<RelatedRowAuthorization> relatedAuthorization) {
    public SemanticQueryOptions {
        order = order == null ? List.of() : List.copyOf(order);
        // null means "not authorized yet", which is different from an empty list.
        relatedAuthorization =
                relatedAuthorization == null ? null : List.copyOf(relatedAuthorization);
    }

    public SemanticQueryOptions(
            SemanticFilterExpression filter,
            List<SemanticOrderTerm> order,
            Integer limit,
            Integer offset,
            String after) {
        this(filter, order, limit, offset, after, null);
    }

    /** Copy with another filter; keeps the authorizer's related-row rules. */
    public SemanticQueryOptions withFilter(SemanticFilterExpression newFilter) {
        return new SemanticQueryOptions(
                newFilter, order, limit, offset, after, relatedAuthorization);
    }

    public SemanticQueryOptions withRelatedAuthorization(List<RelatedRowAuthorization> related) {
        return new SemanticQueryOptions(filter, order, limit, offset, after, related);
    }

    public SemanticQueryOptions() {
        this(null, List.of(), null, null, null);
    }

    public List<SemanticOrderTerm> effectiveOrder() {
        return order;
    }

    public boolean hasCursor() {
        return after != null && !after.isBlank();
    }
}
