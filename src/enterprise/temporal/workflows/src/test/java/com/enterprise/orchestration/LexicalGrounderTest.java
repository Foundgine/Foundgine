package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.orchestration.semantic.ComposedVocabulary;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LexicalGrounderTest {
    private final ComposedVocabulary vocabulary = ComposedVocabulary.load();
    private final LexicalGrounder grounder = new LexicalGrounder(vocabulary);

    @Test void groundsAcmeAcrossCrmAndErpWithoutModelSelectingDomains() {
        var result = grounder.ground("Show me Acme's open orders, their shipment status and tracking numbers", "tenant-a", "corr-1");
        assertEquals(LexicalGrounder.Status.GROUNDED, result.status());
        assertEquals("Acme", result.customerName());
        assertEquals(5, result.plan().fragments().size());
        assertEquals("crm", result.plan().fragments().get(0).domain());
        assertEquals("erp", result.plan().fragments().get(1).domain());
        assertTrue(result.trace().stream().anyMatch(t -> t.level().equals("L8")));
    }

    @Test void planShapeIsDerivedFromTheCompositionLinks() {
        var plan = grounder.ground("Show me Acme's open orders and shipment tracking", "tenant-a", "c").plan();
        var orders = (Map<?, ?>) plan.fragments().get(2).intent().get("where");
        assertEquals("$erp-customer.rows.0.ErpCustomerId", orders.get("ErpCustomerId"));
        assertEquals("Open", orders.get("Status"));
        assertTrue(((Map<?, ?>) plan.fragments().get(3).intent().get("where")).containsKey("ErpOrderId"));
    }

    @Test void asksForCustomerWhenNameIsMissing() {
        var result = grounder.ground("Show me open orders and shipment tracking", "tenant-a", "corr-2");
        assertEquals(LexicalGrounder.Status.NEEDS_CLARIFICATION, result.status());
        assertNull(result.plan());
    }

    @Test void bindsTheSelectedCustomerByCrmIdRatherThanTheAmbiguousName() {
        var plan = grounder.ground("Show me Acme's open orders, their shipment status and tracking numbers",
                "tenant-a", "corr-selected").plan();
        var bound = LexicalGrounder.bindSelection(plan, 205);
        var where = (Map<?, ?>) bound.fragments().get(0).intent().get("where");
        assertEquals(205, where.get("Id"));
        assertFalse(where.containsKey("Name"));
        assertEquals(plan.fragments().subList(1, 5), bound.fragments().subList(1, 5));
    }

    @Test void aliasesComeFromTheDomainVocabularies() {
        var terms = ComposedVocabulary.entityTerms(vocabulary.entity("erp", "SalesOrder"));
        assertTrue(terms.contains("order"));
        assertTrue(ComposedVocabulary.entityTerms(vocabulary.entity("erp", "Shipment")).contains("delivery"));
        assertTrue(ComposedVocabulary.entityTerms(vocabulary.entity("erp", "Invoice")).contains("bill"));
        assertTrue(ComposedVocabulary.entityTerms(vocabulary.entity("crm", "Customer")).contains("client"));
    }

    @Test void refusesToGroundWithoutTrustedTenantContext() {
        var result = grounder.ground("Show me Acme's open orders and shipment tracking", null, "corr-3");
        assertEquals(LexicalGrounder.Status.UNSUPPORTED, result.status());
        assertNull(result.plan());
    }

    @Test void danglingCompositionReferencesAreRejected() {
        rejected("\"TrackingNumber\"]", "\"Tracking\"]", "not a readable field");
        rejected("\"Status\": \"Open\"", "\"Status\": \"Opened\"", "is not in");
    }

    @Test void aListBindingCannotExceedTheDomainsListLimit() {
        rejected("\"take\": 50", "\"take\": 51", "list filter holds at most 50");
    }

    @Test void aParentMustSelectTheFieldItsChildBindsTo() {
        rejected("\"select\": [\"ErpOrderId\", \"Status\", \"Total\"]", "\"select\": [\"Status\", \"Total\"]", "does not select");
    }

    @Test void aLinkInsideOneDomainMustFollowThatModelsRelationship() {
        rejected("\"entity\": \"SalesOrder\", \"field\": \"ErpOrderId\" },\n      \"to\": { \"domain\": \"erp\", \"entity\": \"Shipment\"",
                "\"entity\": \"Customer\", \"field\": \"ErpCustomerId\" },\n      \"to\": { \"domain\": \"erp\", \"entity\": \"Shipment\"",
                "declares no relationship");
    }

    @Test void domainsAreRegisteredByTheCompositionNotByCode() {
        assertEquals(Map.of("crm", "crm", "erp", "erp"), vocabulary.domainQueues());
        var composition = read("composition.v1.json").replace("\"domains\": [",
                "\"domains\": [ { \"name\": \"finance\", \"taskQueue\": \"finance-q\", \"vocabulary\": \"finance.json\" },");
        var extended = ComposedVocabulary.parse(composition, file -> file.equals("finance.json")
                ? "{\"domain\":\"finance\",\"entities\":[]}" : read(file));
        assertEquals("finance-q", extended.domainQueues().get("finance"));
    }

    @Test void aSecondConceptIsGroundedFromConfigurationAlone() {
        var composition = read("composition.v1.json").replace("\"concepts\": [", """
                "concepts": [
                  { "name": "customer-profile",
                    "subject": { "domain": "crm", "entity": "Customer", "field": "Name", "selectedBy": "Id" },
                    "anchors": [ { "domain": "crm", "entity": "Customer", "orFields": ["Email"] } ],
                    "fragments": [ { "id": "crm-profile", "domain": "crm", "entity": "Customer", "select": ["Id", "Email"], "take": 2 } ] },""");
        var two = new LexicalGrounder(ComposedVocabulary.parse(composition, LexicalGrounderTest::read));
        var profile = two.ground("Show client email for Acme", "tenant-a", "c");
        assertEquals("customer-profile", profile.concept());
        assertEquals(1, profile.plan().fragments().size());
        var fulfilment = two.ground("Show me Acme's open orders and shipment tracking", "tenant-a", "c");
        assertEquals("customer-order-fulfilment", fulfilment.concept());
        assertEquals(5, fulfilment.plan().fragments().size());
    }

    private static void rejected(String from, String to, String expected) {
        var original = read("composition.v1.json");
        var changed = original.replace(from, to);
        assertNotEquals(original, changed, "the test edit did not apply");
        var e = assertThrows(IllegalStateException.class, () -> ComposedVocabulary.parse(changed, LexicalGrounderTest::read));
        assertTrue(e.getMessage().contains(expected), e.getMessage());
    }

    private static String read(String file) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of("../../contracts/semantic").resolve(file))
                    .replace("\r\n", "\n");
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
}
