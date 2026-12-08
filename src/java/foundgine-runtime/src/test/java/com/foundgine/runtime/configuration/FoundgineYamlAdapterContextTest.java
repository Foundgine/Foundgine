package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.metadata.IntegrationMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Mirrors the C# FoundgineYamlAdapterContextTests. */
class FoundgineYamlAdapterContextTest {
    private static IFoundgineYamlCredentialProvider credentials(String type) {
        return authentication -> authentication.id().equals("crm-oauth") ? new FoundgineYamlResolvedCredential(type, "s3cret") : null;
    }

    private static IntegrationMetadata integration() {
        return new IntegrationMetadata("Demo", "v1", "fp", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(new AuthenticationMetadata("crm-oauth", "oauth2", "secrets/crm-oauth")));
    }

    @Test
    void propagatesOnlyRequiredClaimsAndResolvesCredentialAtCallTime() {
        var context = FoundgineYamlAdapterContext.create(integration(), "Customer", "crm-oauth",
                List.of("customers.read"), List.of("customers.read", "admin.all"), credentials("oauth2"));
        assertEquals(Set.of("customers.read"), context.propagatedClaims());
        assertEquals("s3cret", context.credential().secret());
        assertFalse(context.credential().toString().contains("s3cret"));
    }

    @Test
    void failsClosedForMissingClaimsUnknownAuthenticationUnresolvedOrWrongTypeCredentials() {
        var integration = integration();
        var denied = assertThrows(SecurityException.class, () -> FoundgineYamlAdapterContext.create(
                integration, "Customer", "crm-oauth", List.of("customers.read"), List.of("orders.read"), credentials("oauth2")));
        assertFalse(denied.getMessage().contains("customers.read"));
        assertThrows(IllegalStateException.class, () -> FoundgineYamlAdapterContext.create(
                integration, "Customer", "missing", List.of(), List.of(), credentials("oauth2")));
        assertThrows(IllegalStateException.class, () -> FoundgineYamlAdapterContext.create(
                integration, "Customer", "crm-oauth", List.of(), List.of(), credentials("api-key")));
        assertNull(FoundgineYamlAdapterContext.create(integration, "Customer", null, List.of(), List.of(), credentials("oauth2")).credential());
    }
}
