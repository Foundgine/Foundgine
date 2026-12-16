package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A domain serves a caller only the rows of the tenant in the caller's verified credential. */
class TenantIsolationTest {
    private static final String AS_OF = "2026-12-11";
    private static final Path DEFINITIONS = Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize();

    private static Definitions.Federation definitions() { return Definitions.load(DEFINITIONS); }

    private static CallerClaimsResolver.CallerContext caller(String tenant, String... claims) {
        return new CallerClaimsResolver.CallerContext(tenant, Set.of(claims));
    }

    private static Set<String> identities(MemoryDomain.Response response) {
        return response.rows().stream().map(MemoryDomain.Row::identity).collect(Collectors.toSet());
    }

    @Test void eachTenantSeesOnlyItsOwnRowsForTheSameCapability() {
        var federation = definitions();
        var finance = new MemoryDomain(federation.domain("finance"));
        var mine = identities(finance.execute("FindOverdueInvoices", null, AS_OF, caller("dev-tenant", "finance.read")));
        var theirs = identities(finance.execute("FindOverdueInvoices", null, AS_OF, caller("other-tenant", "finance.read")));
        assertEquals(Set.of("CUST-2001"), theirs);
        assertFalse(mine.isEmpty());
        assertTrue(mine.stream().noneMatch(theirs::contains), "tenants share no identities");
        assertTrue(mine.stream().allMatch(id -> id.startsWith("CUST-1")));

        var crm = new MemoryDomain(federation.domain("crm"));
        assertEquals(Set.of("CUST-2001"), identities(crm.execute("FindAtRiskCustomers", null, AS_OF, caller("other-tenant", "crm.read"))));
    }

    @Test void identityFilterCannotReachAnotherTenantsRows() {
        var finance = new MemoryDomain(definitions().domain("finance"));
        var response = finance.execute("FindOverdueInvoices", List.of("CUST-2001"), AS_OF, caller("dev-tenant", "finance.read"));
        assertTrue(response.rows().isEmpty(), "asking for another tenant's identity returns nothing, not its row");
    }

    @Test void callerWithoutATenantReadsNothing() {
        var finance = new MemoryDomain(definitions().domain("finance"));
        assertThrows(DomainAccessDeniedException.class, () -> finance.execute("FindOverdueInvoices", null, AS_OF, caller(null, "finance.read")));
        assertThrows(DomainAccessDeniedException.class, () -> finance.execute("FindOverdueInvoices", null, AS_OF, caller("", "finance.read")));
        assertThrows(DomainAccessDeniedException.class, () -> finance.execute("FindOverdueInvoices", null, AS_OF, null));
    }

    @Test void claimsAreStillRequiredForAKnownTenant() {
        var finance = new MemoryDomain(definitions().domain("finance"));
        assertThrows(DomainAccessDeniedException.class, () -> finance.execute("FindOverdueInvoices", null, AS_OF, caller("dev-tenant", "crm.read")));
    }

    @Test void aTenantWithoutDataSeesNoRowsRatherThanAnotherTenantsRows() {
        var finance = new MemoryDomain(definitions().domain("finance"));
        assertTrue(finance.execute("FindOverdueInvoices", null, AS_OF, caller("no-such-tenant", "finance.read")).rows().isEmpty());
    }

    @Test void resolverWithoutTenantSupportFailsClosed() {
        CallerClaimsResolver legacy = token -> Set.of("finance.read");
        var finance = new MemoryDomain(definitions().domain("finance"));
        assertThrows(DomainAccessDeniedException.class, () -> finance.execute("FindOverdueInvoices", null, AS_OF, legacy.resolve("anything")));
    }

    @Test void developmentCallersCarryTheirTenantOverHttp() throws Exception {
        var federation = definitions();
        var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(federation.domain("finance")),
                DomainEndpoint.developmentCallerResolver(federation));
        try {
            var endpoint = new HttpDomainEndpoint("finance", URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            var other = endpoint.execute("FindOverdueInvoices", null, AS_OF, federation.callerByName("other-analyst").token());
            assertEquals(Set.of("CUST-2001"), identities(other));
            var mine = endpoint.execute("FindOverdueInvoices", null, AS_OF, federation.callerByName("analyst").token());
            assertFalse(identities(mine).contains("CUST-2001"));
        } finally { server.stop(0); }
    }

    @Test void callersWithoutATenantDefaultToTheDevTenantAndTenantFilesLoadByName() throws IOException {
        assertEquals("dev-tenant", definitions().callerByName("analyst").tenant());
        assertEquals("other-tenant", definitions().callerByName("other-analyst").tenant());
        var copy = copyDefinitions();
        var callers = copy.resolve("integration/dev-callers.yaml");
        Files.writeString(callers, Files.readString(callers).replaceAll("(?m)^  tenant: .*\\R", ""));
        var loaded = Definitions.load(copy);
        assertEquals(Definitions.DEFAULT_TENANT, loaded.callerByName("other-analyst").tenant(), "an omitted tenant is the default, never inherited");
        assertEquals(Set.of(Definitions.DEFAULT_TENANT, "other-tenant"), loaded.domain("finance").tenantData().keySet());
    }

    @Test void duplicateOrEmptyTenantDataFilesAreRejectedAtLoad() throws IOException {
        var duplicate = copyDefinitions();
        Files.copy(duplicate.resolve("domains/crm/data.yaml"), duplicate.resolve("domains/crm/data.dev-tenant.yaml"));
        assertThrows(RuntimeException.class, () -> Definitions.load(duplicate));

        var empty = copyDefinitions();
        Files.copy(empty.resolve("domains/crm/data.yaml"), empty.resolve("domains/crm/data..yaml"));
        assertThrows(RuntimeException.class, () -> Definitions.load(empty));
    }

    private static Path copyDefinitions() throws IOException {
        var target = Files.createTempDirectory("federation-definitions");
        try (var walk = Files.walk(DEFINITIONS)) {
            for (var source : walk.toList()) {
                var dest = target.resolve(DEFINITIONS.relativize(source).toString());
                if (Files.isDirectory(source)) Files.createDirectories(dest); else Files.copy(source, dest);
            }
        }
        return target;
    }
}
