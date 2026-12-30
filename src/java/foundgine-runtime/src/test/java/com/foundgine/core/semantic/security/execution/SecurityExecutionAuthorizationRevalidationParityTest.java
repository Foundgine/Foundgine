package com.foundgine.core.semantic.security.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionAuthorizationAuthorityState;
import com.foundgine.runtime.authorization.SemanticExecutionAuthorizationRevalidator;
import com.foundgine.core.semantic.SemanticContractSnapshot;
import com.foundgine.core.semantic.authorization.SemanticAuthorizationEvidence;

import org.junit.jupiter.api.Test;

class SecurityExecutionAuthorizationRevalidationParityTest {
    private static SemanticContractSnapshot contract() {
        return new com.foundgine.core.semantic.SemanticModelBuilder()
                .entity(
                        com.foundgine.core.abstractions.EntityId.create("Customer"),
                        "Customer",
                        e ->
                                e.identity(
                                        com.foundgine.core.abstractions.FieldId.create(
                                                "Customer", "Id"),
                                        "Id"))
                .build()
                .freeze()
                .createSnapshot();
    }

    @Test
    void revokedAuthorityFailsClosed() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence =
                new SemanticAuthorizationEvidence(
                        contract.contractFingerprint(), "a", 4L, "authority");
        var authority = new ExecutionAuthorizationAuthorityState(4L, "authority", false);

        assertThrows(
                SecurityException.class,
                () -> revalidator.validate(contract, evidence, authority, new CancellationToken()));
    }

    @Test
    void versionedEvidenceWithoutCurrentAuthorityFailsClosed() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence = new SemanticAuthorizationEvidence(
                contract.contractFingerprint(), "a", 4L, "authority");

        assertThrows(
                IllegalStateException.class,
                () -> revalidator.validate(contract, evidence, null, new CancellationToken()));
    }

    @Test
    void authorityVersionChangeFailsClosed() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence =
                new SemanticAuthorizationEvidence(
                        contract.contractFingerprint(), "a", 4L, "authority");
        var authority = new ExecutionAuthorizationAuthorityState(5L, "authority", true);

        assertThrows(
                IllegalStateException.class,
                () -> revalidator.validate(contract, evidence, authority, new CancellationToken()));
    }

    @Test
    void authorityFingerprintMismatchFailsClosed() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence = new SemanticAuthorizationEvidence(
                contract.contractFingerprint(), "a", 4L, "authority");
        var authority = new ExecutionAuthorizationAuthorityState(4L, "different-authority", true);

        assertThrows(
                IllegalStateException.class,
                () -> revalidator.validate(contract, evidence, authority, new CancellationToken()));
    }

    @Test
    void authorityWithoutFingerprintFailsClosed() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence = new SemanticAuthorizationEvidence(
                contract.contractFingerprint(), "a", 4L, "authority");
        var authority = new ExecutionAuthorizationAuthorityState(4L, " ", true);

        assertThrows(
                IllegalStateException.class,
                () -> revalidator.validate(contract, evidence, authority, new CancellationToken()));
    }

    @Test
    void currentAuthorityCannotValidateUnversionedEvidence() {
        var revalidator = new SemanticExecutionAuthorizationRevalidator();
        var contract = contract();
        var evidence = new SemanticAuthorizationEvidence(contract.contractFingerprint(), "a");
        var authority = new ExecutionAuthorizationAuthorityState(4L, "authority", true);

        assertThrows(
                IllegalStateException.class,
                () -> revalidator.validate(contract, evidence, authority, new CancellationToken()));
    }

}
