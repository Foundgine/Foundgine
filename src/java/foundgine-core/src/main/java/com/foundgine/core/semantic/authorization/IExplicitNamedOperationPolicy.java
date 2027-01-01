package com.foundgine.core.semantic.authorization;

/**
 * Marks a policy whose named-operation lookup grants an operation only when it was explicitly declared.
 * The default {@link ISemanticAuthorizationPolicy} lookup falls back to coarse read access, so a policy without
 * this marker cannot authorize an export: read access would silently become export access.
 */
public interface IExplicitNamedOperationPolicy extends ISemanticAuthorizationPolicy {}
