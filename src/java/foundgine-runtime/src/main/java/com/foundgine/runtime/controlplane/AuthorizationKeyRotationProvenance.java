package com.foundgine.runtime.controlplane;

import java.util.UUID;

public record AuthorizationKeyRotationProvenance(
        UUID operatorId, long rotationSequence, String credentialFingerprint) {

    public static final UUID EMPTY_OPERATOR_ID = new UUID(0L, 0L);
}
