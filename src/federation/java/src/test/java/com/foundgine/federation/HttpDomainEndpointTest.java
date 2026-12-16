package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class HttpDomainEndpointTest {
    private Definitions.Federation definitions() {
        return Definitions.load(Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());
    }

    @Test void metadataAndCapabilityExecutionRoundTripOverHttp() throws Exception {
        var federation = definitions();
        var finance = federation.domain("finance");
        var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(finance),
                DomainEndpoint.developmentCallerResolver(federation));
        try {
            var endpoint = new HttpDomainEndpoint("finance", URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            var metadata = endpoint.metadata();
            assertEquals("finance", metadata.domain());
            assertEquals(finance.fingerprint(), metadata.fingerprint());
            var analyst = federation.callerByName("analyst");
            var response = endpoint.execute("FindOverdueInvoices", null, "2026-12-11", analyst.token());
            assertEquals("finance", response.domain());
            assertEquals("FindOverdueInvoices", response.capability());
            assertFalse(response.rows().isEmpty());
        } finally { server.stop(0); }
    }

    @Test void publishesSharedIntentMetadataSeparatelyFromFederationTransportMetadata() throws Exception {
        var federation = definitions();
        var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(federation.domain("finance")),
                DomainEndpoint.developmentCallerResolver(federation));
        try {
            var base = "http://127.0.0.1:" + server.getAddress().getPort();
            var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(base + "/.well-known/foundgine/domain-metadata")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            @SuppressWarnings("unchecked") var metadata = (java.util.Map<String, Object>) com.foundgine.workflow.Json.parse(response.body());
            assertEquals("foundgine.intent-domain-metadata.v1", metadata.get("schema"));
            assertEquals("finance", metadata.get("domain"));
            assertTrue(metadata.containsKey("subworkflows"));

            var endpoint = new HttpDomainEndpoint("finance", URI.create(base));
            assertEquals(federation.domain("finance").fingerprint(), endpoint.metadata().fingerprint());
        } finally { server.stop(0); }
    }

    @Test void remoteEndpointsComposeAcrossAllThreeDomains() throws Exception {
        var federation = definitions();
        var servers = new java.util.ArrayList<com.sun.net.httpserver.HttpServer>();
        var endpoints = new java.util.ArrayList<DomainEndpoint>();
        try {
            for (var domain : federation.domains()) {
                var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(domain),
                        DomainEndpoint.developmentCallerResolver(federation));
                servers.add(server);
                endpoints.add(new HttpDomainEndpoint(domain.name(), URI.create("http://127.0.0.1:" + server.getAddress().getPort())));
            }
            var orchestrator = GeneratedFederationCatalog.createOrchestrator(federation, endpoints,
                    DomainEndpoint.developmentCallerResolver(federation));
            var analyst = federation.callerByName("analyst");
            var outcome = orchestrator.ask(GeneratedFederationCatalog.WORKFLOW_NAME,
                    "Show me customers with overdue invoices and open support tickets.", analyst.token(), "2026-12-11");
            assertEquals("COMPLETED", outcome.status());
            assertEquals(java.util.Set.of("crm", "finance", "support"), java.util.Set.copyOf(outcome.domains()));
            assertFalse(outcome.rows().isEmpty());
        } finally { servers.forEach(server -> server.stop(0)); }
    }

    @Test void domainAuthorizationDenialIsMappedToSharedException() throws Exception {
        var federation = definitions();
        var server = DomainHttpHost.start(new InetSocketAddress("127.0.0.1", 0), new MemoryDomain(federation.domain("finance")),
                DomainEndpoint.developmentCallerResolver(federation));
        try {
            var endpoint = new HttpDomainEndpoint("finance", URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            assertThrows(DomainAccessDeniedException.class,
                    () -> endpoint.execute("FindOverdueInvoices", null, "2026-12-11", "not-a-valid-token"));
        } finally { server.stop(0); }
    }
}
