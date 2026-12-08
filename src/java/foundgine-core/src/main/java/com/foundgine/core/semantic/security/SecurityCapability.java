package com.foundgine.core.semantic.security;

/**
 * Java implementation corresponding to {@code Foundgine.Core.Semantic.Security.SecurityCapability}.
 *
 * <p>What may be done. Kept distinct from restrictions and execution invariants.
 */
public record SecurityCapability(String id, String operation, String resourceScope) {}
