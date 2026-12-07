package com.foundgine.core.abstractions;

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
