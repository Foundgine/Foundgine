package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** What a source adapter is allowed to use for one segment: its credential and the trusted claims it may forward. */
public record FoundgineYamlAdapterContext(FoundgineYamlResolvedCredential credential, Set<String> propagatedClaims) {
    public FoundgineYamlAdapterContext { propagatedClaims = Set.copyOf(propagatedClaims); }

    /**
     * Builds the adapter context for one source segment. Fails closed when the caller lacks a required claim, when the
     * authentication reference is unknown, or when the host cannot resolve a credential of the declared type.
     * Only the claims the segment requires are propagated (least privilege). Error messages never contain claim values or secrets.
     */
    public static FoundgineYamlAdapterContext create(IntegrationMetadata integration, String modelName,
            String authenticationRef, Collection<String> requiredClaims, Collection<String> callerClaims,
            IFoundgineYamlCredentialProvider credentials) {
        Objects.requireNonNull(integration, "integration");
        Objects.requireNonNull(requiredClaims, "requiredClaims");
        Objects.requireNonNull(callerClaims, "callerClaims");
        Objects.requireNonNull(credentials, "credentials");

        Set<String> granted = new HashSet<>(callerClaims);
        if (!granted.containsAll(requiredClaims))
            throw new SecurityException("The caller does not hold the claims required to read '" + modelName + "'.");

        FoundgineYamlResolvedCredential credential = null;
        if (authenticationRef != null) {
            AuthenticationMetadata authentication = integration.authentication().stream()
                    .filter(x -> x.id().equals(authenticationRef)).findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "Authentication '" + authenticationRef + "' is not declared by this integration."));
            credential = credentials.resolve(authentication);
            if (credential == null)
                throw new IllegalStateException("The host could not resolve authentication '" + authenticationRef + "'.");
            if (!credential.type().equals(authentication.type()))
                throw new IllegalStateException("Authentication '" + authenticationRef + "' resolved to a credential of the wrong type.");
        }
        return new FoundgineYamlAdapterContext(credential, new HashSet<>(requiredClaims));
    }
}
