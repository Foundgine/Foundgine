package com.foundgine.federation.mutation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.foundgine.federation.CallerClaimsResolver;
import com.foundgine.federation.OwnerApiHost;
import com.foundgine.federation.sync.MemoryTransport;
import com.foundgine.federation.sync.Migrator;
import com.foundgine.federation.sync.OutboxRelay;
import com.foundgine.federation.sync.ProjectionConsumer;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * OnboardCustomer against real PostgreSQL: the generated migrations, the three owner APIs over HTTP, the mutation endpoint and
 * the CustomerHealth projection. Temporal and Kafka are replaced by an in-process runner and transport.
 *
 * <p>Set FOUNDGINE_TEST_JDBC to a server URL without database, e.g. {@code jdbc:postgresql://localhost:5432/}, holding the
 * empty databases crm, finance, support and health, and FOUNDGINE_TEST_JDBC_QUERY to e.g. {@code ?user=postgres&password=x}.
 */
@EnabledIfEnvironmentVariable(named = "FOUNDGINE_TEST_JDBC", matches = ".+")
class MutationDatabaseTest {
    private static final Map<String, String> DATABASES =
            Map.of("crm-api", "crm", "finance-api", "finance", "support-api", "support", "customer-health-api", "health");

    private static final CallerClaimsResolver CALLERS = new CallerClaimsResolver() {
        public Set<String> resolveClaims(String token) { return resolve(token).claims(); }
        @Override public CallerClaimsResolver.CallerContext resolve(String token) {
            if ("worker".equals(token) || "operator".equals(token)) return new CallerClaimsResolver.CallerContext("dev-tenant", MutationTest.ALL);
            if ("other".equals(token)) return new CallerClaimsResolver.CallerContext("other-tenant", MutationTest.ALL);
            return new CallerClaimsResolver.CallerContext(null, Set.of());
        }
    };

    private final SyncPlan sync = MutationTest.sync();
    private final Map<String, Object> results = new LinkedHashMap<>();
    private final Map<String, String> started = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newHttpClient();

    private static String url(String service) {
        return System.getenv("FOUNDGINE_TEST_JDBC") + DATABASES.get(service)
                + System.getenv().getOrDefault("FOUNDGINE_TEST_JDBC_QUERY", "");
    }

    @Test
    void onboardingCommitsAcrossServicesAndCompensatesOnFailure() throws Exception {
        var servers = new ArrayList<HttpServer>();
        var connections = new LinkedHashMap<String, Connection>();
        var endpoints = new LinkedHashMap<String, URI>();
        try {
            for (var service : DATABASES.keySet()) {
                var connection = DriverManager.getConnection(url(service));
                connections.put(service, connection);
                Migrator.migrate(connection, sync, service);
                if (service.equals("customer-health-api")) continue;
                var server = OwnerApiHost.start(new InetSocketAddress("127.0.0.1", 0), sync, service, url(service), CALLERS);
                servers.add(server);
                endpoints.put(service, URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
            }
            var port = new HttpStepPort(endpoints, "worker");
            var api = MutationApi.start(new InetSocketAddress("127.0.0.1", 0), MutationPlan.load(sync), CALLERS, new MutationRunner() {
                public boolean start(String tenant, MutationPlanner.Prepared p) {
                    var previous = started.putIfAbsent(tenant + ":" + p.mutationId(), p.fingerprint());
                    if (previous != null) return previous.equals(p.fingerprint());
                    results.put(tenant + ":" + p.mutationId(), MutationSaga.run(port, tenant, p.mutationId(), p.mutation(), p.steps()));
                    return true;
                }
                @SuppressWarnings("unchecked")
                public Map<String, Object> status(String tenant, String id) { return (Map<String, Object>) results.get(tenant + ":" + id); }
            });
            servers.add(api);
            var base = "http://127.0.0.1:" + api.getAddress().getPort() + "/api/mutations";

            // Finance refuses the second invoice (its id is taken): everything before it is removed again.
            assertEquals(202, post(base, "operator", body("seed", "CUST-7001", "-7", "INV-TAKEN")).statusCode());
            assertEquals("COMPLETED", status(base, "seed").get("status"), status(base, "seed").toString());
            assertEquals(202, post(base, "operator", body("m1", "CUST-9001", "-9", "INV-TAKEN")).statusCode());
            var failed = status(base, "m1");
            assertEquals("COMPENSATED", failed.get("status"), failed.toString());
            assertEquals(List.of("compensated", "compensated", "compensated", "failed", "not_run", "not_run"),
                    SyncPlan.objects(failed.get("steps")).stream().map(s -> s.get("status")).toList());
            assertEquals(0, count(connections.get("crm-api"), "crm.customers where customer_number = 'CUST-9001'"));
            assertEquals(0, count(connections.get("finance-api"), "finance.billing_accounts where customer_number = 'CUST-9001'"));
            assertEquals(1, count(connections.get("finance-api"), "finance.invoices where id = 'INV-TAKEN'"));

            // The same customer can be resubmitted under a new id, and the projection accepts it after the delete.
            assertEquals(202, post(base, "operator", body("m2", "CUST-9001", "-9", "INV-92")).statusCode());
            assertEquals("COMPLETED", status(base, "m2").get("status"), status(base, "m2").toString());
            assertEquals(1, count(connections.get("crm-api"), "crm.customers where customer_number = 'CUST-9001' and row_version = 3"));

            var transport = new MemoryTransport(3);
            var projection = new ProjectionConsumer(sync, "customer-health-api", connections.get("customer-health-api"), transport, "h1");
            try (var consumer = transport.consumer(projection.group(), projection.topics())) {
                for (var service : List.of("crm-api", "finance-api", "support-api"))
                    new OutboxRelay(sync, service, connections.get(service), transport).drain();
                projection.run(consumer, 1000, 2, Duration.ZERO);
            }
            assertEquals(1, count(connections.get("customer-health-api"),
                    "customer_health.customer_health where customer_number = 'CUST-9001' and open_tickets = 1"));

            // Open intent: the database refuses an invoice for an account that does not exist, so the customer is removed again.
            var open = MutationTest.OPEN.replace("CUST-9001", "CUST-6001").replace("C-9", "C-6").replace("BA-9", "BA-6").replace("INV-90", "INV-60");
            assertEquals(202, post(base, "operator", open.replace("{\"from\":\"a.Id\"}", "\"BA-NONE\"")).statusCode());
            var orphan = status(base, "o1");
            assertEquals("COMPENSATED", orphan.get("status"), orphan.toString());
            assertEquals(0, count(connections.get("crm-api"), "crm.customers where customer_number = 'CUST-6001'"));
            assertEquals(0, count(connections.get("finance-api"), "finance.billing_accounts where id = 'BA-6'"));
            assertEquals(202, post(base, "operator", open.replace("\"o1\"", "\"o2\"")).statusCode());
            assertEquals("COMPLETED", status(base, "o2").get("status"), status(base, "o2").toString());
            assertEquals(1, count(connections.get("finance-api"), "finance.invoices where id = 'INV-60' and billing_account_id = 'BA-6'"));

            // Same id and content: not run twice. Same id, other content: refused.
            assertEquals(202, post(base, "operator", body("m2", "CUST-9001", "-9", "INV-92")).statusCode());
            assertEquals(409, post(base, "operator", body("m2", "CUST-9002", "-8", "INV-93")).statusCode());
            assertEquals(403, post(base, "nobody", body("m3", "CUST-9003", "-3", "INV-94")).statusCode());
            assertEquals(404, get(base + "/m2", "other").statusCode());

            // A worker credential for another tenant than the submitter's writes nothing.
            assertEquals(202, post(base, "other", body("m4", "CUST-9004", "-4", "INV-95")).statusCode());
            var foreign = SyncPlan.map(Json.parse(get(base + "/m4", "other").body()));
            assertEquals(0, count(connections.get("crm-api"), "crm.customers where customer_number = 'CUST-9004'"));
            assertEquals("COMPENSATION_FAILED", foreign.get("status"), foreign.toString());

            // Owner steps are idempotent, a compensation bars a late apply, and a row changed by someone else is kept.
            var step = new Step("customer", "crm-api", "Customer@v1",
                    Map.of("Id", "C-5", "CustomerNumber", "CUST-5", "Name", "a", "Segment", "s", "ChurnRisk", "low"));
            var event = port.apply("dev-tenant", "direct", step);
            assertEquals(event, port.apply("dev-tenant", "direct", step));
            assertEquals(true, port.compensate("dev-tenant", "direct", step));
            assertEquals(true, port.compensate("dev-tenant", "direct", step));
            assertEquals(false, port.compensate("dev-tenant", "late", step));
            assertThrowsRejected(() -> port.apply("dev-tenant", "late", step));
            port.apply("dev-tenant", "changed", step);
            connections.get("crm-api").createStatement().execute("update crm.customers set row_version = row_version + 1 where id = 'C-5'");
            assertThrowsRejected(() -> port.compensate("dev-tenant", "changed", step));
            assertEquals(1, count(connections.get("crm-api"), "crm.customers where id = 'C-5'"));
        } finally {
            servers.forEach(s -> s.stop(0));
            for (var c : connections.values()) c.close();
        }
    }

    private static void assertThrowsRejected(Runnable action) {
        org.junit.jupiter.api.Assertions.assertThrows(StepRejectedException.class, action::run);
    }

    private static String body(String mutationId, String customer, String suffix, String secondInvoice) {
        return "{\"mutationId\":\"" + mutationId + "\",\"intent\":\"onboard a customer\"," + MutationTest.INPUT
                .replace("CUST-9001", customer).replace("C-9", "C" + suffix).replace("BA-9", "BA" + suffix)
                .replace("INV-90", "INV" + suffix + "-a").replace("INV-91", secondInvoice).replace("\"T-90\"", "\"T" + suffix + "\"") + "}";
    }

    private HttpResponse<String> post(String url, String token, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String url, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, Object> status(String base, String id) throws Exception {
        return SyncPlan.map(Json.parse(get(base + "/" + id, "operator").body()));
    }

    private static long count(Connection connection, String from) throws Exception {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("select count(*) from " + from)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
