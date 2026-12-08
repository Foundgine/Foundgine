package com.foundgine.core.semantic.capabilities;

import java.util.List;

/**
 * Java implementation corresponding to {@code Foundgine.Core.Semantic.Capabilities.SemanticCapabilityContract}.
 *
 * <p>Canonical, machine-readable description of the semantic application surface. The contract is
 * descriptive and never replaces execution-time authorization.
 */
public record SemanticCapabilityContract(int version, List<SemanticCapability> capabilities) {}
