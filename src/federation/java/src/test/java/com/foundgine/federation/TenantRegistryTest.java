package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.federation.mutation.MutationApi;
import com.foundgine.federation.mutation.MutationPlan;
import com.foundgine.federation.mutation.MutationPlanner;
import com.foundgine.federation.mutation.MutationRunner;
import com.foundgine.federation.sync.SyncPlan;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A tenant outside the declared list is refused before any domain is called. */
class TenantRegistryTest {
    private static final Definitions.Federation FEDERATION =
            Definitions.load(Path.of("..", "..", "..", "codegen", "input", "Customer360", "definitions"));

    @Test
    void anUnknownTenantIsDeniedWithoutDispatch() {
        var claims = Set.copyOf(FEDERATION.callerByName("analyst").claims());
        CallerClaimsResolver resolver = new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String token) { return claims; }
            @Override public CallerContext resolve(String token) { return new CallerContext("another-tenant", claims); }
        };
        var calls = new int[1];
        List<DomainEndpoint> endpoints = FEDERATION.domains().stream().map(d -> {
            var inner = DomainEndpoint.inProcess(new MemoryDomain(d), resolver);
            return (DomainEndpoint) new DomainEndpoint() {
                @Override public String domain() { return inner.domain(); }
                @Override public DomainMetadata metadata() { return inner.metadata(); }
                @Override public MemoryDomain.Response execute(String c, List<String> ids, String asOf, String token) {
                    calls[0]++;
                    return inner.execute(c, ids, asOf, token);
                }
            };
        }).toList();
        var outcome = GeneratedFederationCatalog.createOrchestrator(FEDERATION, endpoints, resolver)
                .ask(GeneratedFederationCatalog.DEFAULT_TARGET, "Find customers with invoices", "any", "2026-12-11");
        assertEquals("DENIED", outcome.status());
        assertEquals(0, calls[0]);
        assertTrue(outcome.rows().isEmpty());
    }

    @Test
    void aDomainCalledDirectlyRefusesAnUnknownTenant() {
        var claims = Set.copyOf(FEDERATION.callerByName("analyst").claims());
        CallerClaimsResolver unknown = new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String token) { return claims; }
            @Override public CallerContext resolve(String token) { return new CallerContext("another-tenant", claims); }
        };
        var finance = FEDERATION.domain("finance");
        var endpoint = DomainEndpoint.inProcess(new MemoryDomain(finance), unknown.admittingOnly(FEDERATION::admitsTenant));
        var capability = finance.capabilities().get(0).name();
        assertThrows(DomainAccessDeniedException.class, () -> endpoint.execute(capability, null, "2026-12-11", "any"));
    }

    @Test
    void theMutationApiRefusesAnUnknownTenantBeforeTheRunner() throws Exception {
        CallerClaimsResolver unknown = new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String token) { return Set.of(); }
            @Override public CallerContext resolve(String token) { return new CallerContext("another-tenant", Set.of()); }
        };
        var plan = MutationPlan.load(SyncPlan.load(Path.of("..", "..", "..", "codegen", "output", "Customer360", "sync", "sync-plan.v1.json")));
        var runner = new MutationRunner() {
            @Override public boolean start(String tenant, MutationPlanner.Prepared prepared) { throw new AssertionError("runner reached"); }
            @Override public Map<String, Object> status(String tenant, String id) { throw new AssertionError("runner reached"); }
        };
        var server = MutationApi.start(new InetSocketAddress("127.0.0.1", 0), plan, unknown.admittingOnly(FEDERATION::admitsTenant), runner);
        try {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/mutations/m1"))
                    .header("Authorization", "Bearer any").build();
            assertEquals(403, HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void onlyDeclaredTenantsAreAdmitted() {
        assertTrue(FEDERATION.admitsTenant("dev-tenant"));
        assertTrue(FEDERATION.admitsTenant("other-tenant"));
        assertTrue(!FEDERATION.admitsTenant("another-tenant"));
    }
}
