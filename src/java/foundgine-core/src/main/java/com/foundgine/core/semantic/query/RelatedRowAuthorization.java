package com.foundgine.core.semantic.query;

import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.abstractions.RelationshipId;

import java.util.Objects;

/**
 * Row rule for the rows reached through one relationship by a filter or an aggregate ordering.
 * Written by the semantic authorizer; a {@code null} predicate records that the relationship was
 * checked and its rows are unrestricted. Providers must apply it inside the related-row query.
 */
public record RelatedRowAuthorization(
        RelationshipId relationship, AuthorizationPredicate predicate) {
    public RelatedRowAuthorization {
        Objects.requireNonNull(relationship, "relationship");
    }
}
