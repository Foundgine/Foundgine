package com.foundgine.runtime.controlplane;

/** Java implementation corresponding to {@code Foundgine.Runtime.ControlPlane.AuthorizationIntegrityKeyDescriptor}. */
public record AuthorizationIntegrityKeyDescriptor(
        String keyId, AuthorizationIntegrityKeyState state) {}
