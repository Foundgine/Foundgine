package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.federation.sync.SyncPlan;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Generated. Contract of the Customer360 Java services against the YAML definitions, the generated catalog and the sync plan. */
class ServiceContractTest {
    record Case(String id, String kind, String domain, String domainHost, int port, String asset, String topic, List<String> subscriptions) {}

    static final List<Case> CASES = List.of(
        new Case("crm-api", "owner", "crm", "csharp", 4811, "crm-postgres", "foundgine.api.crm-api.events", List.of()),
        new Case("finance-api", "owner", "finance", "csharp", 4812, "finance-postgres", "foundgine.api.finance-api.events", List.of()),
        new Case("commerce-api", "owner", "commerce", "csharp", 4814, "commerce-postgres", "foundgine.api.commerce-api.events", List.of()),
        new Case("support-api", "owner", "support", "csharp", 4813, "support-postgres", "foundgine.api.support-api.events", List.of()),
        new Case("customer-health-api", "stitching", null, null, 0, "customer-health-postgres", "foundgine.api.customer-health-api.events", List.of("crm-api|Customer@v1", "finance-api|BillingAccount@v1", "support-api|Requester@v1", "support-api|Ticket@v1")));

    static Definitions.Federation definition;
    static SyncPlan plan;

    @BeforeAll
    static void load() {
        definition = Definitions.load(Path.of(GeneratedPaths.definitions()));
        plan = SyncPlan.load(Path.of(GeneratedPaths.syncPlan()));
    }

    @Test
    void catalogMatchesTheDefinitions() {
        assertEquals(GeneratedFederationCatalog.FEDERATION_NAME, definition.name());
        assertEquals(GeneratedFederationCatalog.FEDERATION_VERSION, definition.version());
        assertEquals(GeneratedFederationCatalog.DOMAINS.size(), definition.domains().size());
        for (var expected : GeneratedFederationCatalog.DOMAINS) {
            var domain = definition.domain(expected.name());
            assertNotNull(domain, "domain " + expected.name());
            assertTrue(expected.host().equalsIgnoreCase(domain.host()), "host of " + expected.name());
            assertEquals(expected.endpoint(), domain.endpoint(), "endpoint of " + expected.name());
        }
        for (var expected : GeneratedFederationCatalog.MODELS) {
            var model = definition.domain(expected.domain()).model(expected.name(), expected.version());
            assertNotNull(model, "model " + expected.domain() + "." + expected.name());
            assertEquals(new TreeSet<>(expected.properties()), new TreeSet<>(model.properties().stream().map(Definitions.Property::name).toList()),
                "properties of " + expected.name());
        }
    }

    @Test
    void servicesFollowTheirDomains() {
        for (var c : CASES) {
            if (c.domain() == null) continue;
            var domain = definition.domain(c.domain());
            assertNotNull(domain, c.id() + " domain " + c.domain());
            assertTrue(c.domainHost() == null || c.domainHost().equalsIgnoreCase(domain.host()), c.id() + " host");
        }
    }

    @Test
    void ownerPortsAreUniqueAndApartFromTheDomainEndpoints() {
        Set<Integer> seen = new TreeSet<>();
        for (var d : definition.domains()) seen.add(URI.create(d.endpoint()).getPort());
        for (var c : CASES) {
            if (c.port() == 0) continue;
            assertTrue(seen.add(c.port()), c.id() + " port " + c.port() + " is already used by a domain endpoint or another service");
        }
    }

    @Test
    void syncPlanDescribesTheServices() {
        for (var c : CASES) {
            assertTrue(plan.serviceIds().contains(c.id()), c.id() + " is in the sync plan");
            Map<String, Object> service = plan.service(c.id());
            assertEquals(c.domain(), SyncPlan.strOrNull(service, "domain"), c.id() + " domain");
            assertEquals(c.asset(), SyncPlan.str(SyncPlan.map(service.get("database")), "asset"), c.id() + " database asset");
            assertEquals(c.topic(), SyncPlan.str(SyncPlan.map(service.get("events")), "topic"), c.id() + " events topic");
            Set<String> subscriptions = new TreeSet<>();
            for (var s : SyncPlan.objects(service.get("subscriptions"))) subscriptions.add(SyncPlan.str(s, "from") + "|" + SyncPlan.str(s, "model"));
            assertEquals(new TreeSet<>(c.subscriptions()), subscriptions, c.id() + " subscriptions");
        }
    }
}
