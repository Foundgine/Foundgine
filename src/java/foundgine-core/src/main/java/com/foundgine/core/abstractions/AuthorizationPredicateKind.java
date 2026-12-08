package com.foundgine.core.abstractions;

/** Java implementation corresponding to {@code Foundgine.Core.Abstractions.AuthorizationPredicateKind}. */
public enum AuthorizationPredicateKind {
    PARAMETER,
    CONTEXT_PARAMETER,
    RESOURCE_PARAMETER,
    MEMBER_ACCESS,
    CONSTANT,
    EQUAL,
    NOT_EQUAL,
    AND,
    OR,
    NOT
}
