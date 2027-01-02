package com.foundgine.samples.supplychain.advanced.yaml.mutation;

import com.foundgine.core.semantic.security.warrants.ISecurityWarrantKeyResolver;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.core.semantic.security.warrants.CapabilityGrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrant;
import com.foundgine.core.semantic.security.warrants.SecurityWarrantConstraints;
import com.foundgine.runtime.security.warrants.MemorySecurityWarrantReplayStore;
import com.foundgine.runtime.security.warrants.MemorySecurityWarrantRevocationStore;
import com.foundgine.runtime.security.warrants.SecurityWarrantSigner;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Issues the short-lived signed warrant that tells the mutation engine who is executing, so the engine can refuse
 * execution by the approver. A per-process demo key: a real host takes warrants from its identity system.
 */
public final class MutationWarrantAuthority {
    static final String ISSUER = "supplychain-sample";
    private static final String AUDIENCE = "supplychain-mutations";
    private static final String KEY_ID = "sample-host-key";

    private final KeyPair keys = generate();
    final MemorySecurityWarrantReplayStore replays = new MemorySecurityWarrantReplayStore();
    final MemorySecurityWarrantRevocationStore revocations = new MemorySecurityWarrantRevocationStore();

    ISecurityWarrantKeyResolver resolver() {
        return keyId -> {
            if (!KEY_ID.equals(keyId)) throw new SecurityException("Unknown warrant key.");
            return (RSAPublicKey) keys.getPublic();
        };
    }

    SecurityExecutionContext contextFor(String subject, String tenant, List<CapabilityGrant> grants) {
        Instant now = Instant.now();
        var warrant = SecurityWarrantSigner.sign(SecurityWarrant.ofDefaults(
                UUID.randomUUID().toString(), ISSUER, subject, AUDIENCE, grants,
                SecurityWarrantConstraints.UNRESTRICTED, now.minusSeconds(5), now.plusSeconds(60),
                UUID.randomUUID().toString(), KEY_ID, null, new byte[0]), keys.getPrivate());
        return new SecurityExecutionContext(warrant, subject, AUDIENCE, tenant, null);
    }

    private static KeyPair generate() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("RSA is unavailable.", e);
        }
    }
}
