package com.foundgine.runtime.controlplane;

import java.util.UUID;

/**
 * Java implementation corresponding to {@code Foundgine.Runtime.ControlPlane.AuthorizationKeyRotationProvenance}.
 *
 * <p><b>Java implementation note:</b> {@code Guid} is represented as {@link UUID}; C#'s {@code Guid.Empty}
 * sentinel is represented as the all-zero UUID {@code new UUID(0L, 0L)}.
 */
public record AuthorizationKeyRotationProvenance(
        UUID operatorId, long rotationSequence, String credentialFingerprint) {

    public static final UUID EMPTY_OPERATOR_ID = new UUID(0L, 0L);
}
