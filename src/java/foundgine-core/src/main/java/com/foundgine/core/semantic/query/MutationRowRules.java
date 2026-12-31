package com.foundgine.core.semantic.query;

import com.foundgine.core.abstractions.AuthorizationPredicate;

import java.util.List;

/**
 * Row rules for one mutation operation, written by the mutation authorizer. {@code target} limits the rows the
 * operation may change; {@code related} limits the rows its filter may read through relationships; {@code values}
 * must hold for the values a create, upsert or update writes.
 */
public record MutationRowRules(AuthorizationPredicate target, List<RelatedRowAuthorization> related, AuthorizationPredicate values) {
    public MutationRowRules {
        related = List.copyOf(related);
    }

    public boolean restricts() {
        return target != null || values != null || related.stream().anyMatch(x -> x.predicate() != null);
    }
}
