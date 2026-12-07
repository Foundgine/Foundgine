package com.foundgine.runtime.controlplane;

public record AuthorizationIntegrityKeyDescriptor(
        String keyId, AuthorizationIntegrityKeyState state) {}
