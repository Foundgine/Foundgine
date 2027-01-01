package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** "find invoices" lists a domain's records, under that domain's claim and the caller's tenant. */
class RecordListingTest {
    private static final Definitions.Federation F = Definitions.load(
            Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());

    private static Orchestrator orchestrator(Definitions.Federation f) {
        return new Orchestrator(f, f.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), f)).toList());
    }

    private static Orchestrator.Outcome ask(String intent, String caller) {
        var endpoints = F.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), F)).toList();
        return new Orchestrator(F, endpoints).ask("customer-health", intent, F.callerByName(caller).token(), "2026-12-11");
    }

    @Test void listsOnlyPublishedFieldsOfTheCallersTenant() {
        var mine = ask("Find invoices", "analyst");
        assertEquals("COMPLETED", mine.status());
        assertEquals(7, mine.rows().size());
        assertEquals(Set.of("Id", "BillingAccountId", "Amount", "DueDate", "Status"), mine.rows().get(0).keySet());
        var theirs = ask("Find invoices", "other-analyst");
        assertEquals(Set.of("7000.00", "120.00"), theirs.rows().stream().map(r -> r.get("Amount")).collect(Collectors.toSet()));
    }

    @Test void requiresTheDomainsReadClaim() {
        var outcome = ask("Find invoices", "account-manager");
        assertEquals("DENIED", outcome.status());
        assertTrue(outcome.rows().isEmpty());
    }

    @Test void wordsBeyondTheRecordNameDoNotListRecords() {
        for (var intent : List.of("Find products", "Find paid invoices", "Find invoices and tickets", "Find invoices or payments", "Find accounts"))
            assertFalse(ask(intent, "analyst").plan().records(), intent);
    }

    @Test void customersWithARecordStillReturnCustomers() {
        var outcome = ask("Show me customers with invoices", "analyst");
        assertFalse(outcome.plan().records());
        assertTrue(outcome.rows().stream().allMatch(r -> r.containsKey("CustomerNumber")));
    }

    @Test void anotherRecordWithConditionsIsAskedAboutRatherThanAnsweredWithCustomers() {
        for (var intent : List.of("Find orders with returns", "Find billing accounts with overdue invoices", "Find customer invoices and payments")) {
            var outcome = ask(intent, "analyst");
            assertEquals("NEEDS_CLARIFICATION", outcome.status(), intent);
            assertTrue(outcome.rows().isEmpty(), intent);
        }
    }

    @Test void customerBeforeARecordNameListsThatRecord() {
        var outcome = ask("Find customer tickets", "analyst");
        assertEquals("ListTickets", outcome.plan().steps().get(0).capability());
        assertTrue(outcome.plan().records());
    }

    @Test void pagesFollowTheCursorWithoutGapsOrRepeats() {
        var ids = new java.util.ArrayList<Object>();
        String cursor = null;
        do {
            var page = orchestrator(F).ask("customer-health", "Find invoices", F.callerByName("analyst").token(), "2026-12-11", 3, cursor);
            assertTrue(page.rows().size() <= 3);
            page.rows().forEach(r -> ids.add(r.get("Id")));
            cursor = page.nextCursor();
        } while (cursor != null && ids.size() < 50);
        assertEquals(List.of("INV-1", "INV-2", "INV-3", "INV-4", "INV-5", "INV-6", "INV-7"), ids);
    }

    @Test void aCursorOnlyWorksForItsOwnListing() {
        var token = F.callerByName("analyst").token();
        var cursor = orchestrator(F).ask("customer-health", "Find invoices", token, "2026-12-11", 1, null).nextCursor();
        assertThrows(IllegalArgumentException.class, () -> orchestrator(F).ask("customer-health", "Find payments", token, "2026-12-11", 1, cursor));
    }

    @Test void aRestrictedFieldIsLeftOutForACallerWithoutItsClaim() throws Exception {
        var source = Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize();
        var copy = java.nio.file.Files.createTempDirectory("fields");
        try (var paths = java.nio.file.Files.walk(source)) {
            for (var path : paths.toList()) {
                var target = copy.resolve(source.relativize(path).toString());
                if (java.nio.file.Files.isDirectory(path)) java.nio.file.Files.createDirectories(target);
                else java.nio.file.Files.copy(path, target);
            }
        }
        var domain = Definitions.loadDomain(copy.resolve("domains/finance"), "finance", "csharp", "http://localhost:1");
        var yaml = copy.resolve("domains/finance/domain.yaml");
        var text = java.nio.file.Files.readString(yaml);
        var field = "{ name: Amount, value: Amount }";
        assertTrue(text.contains(field));
        java.nio.file.Files.writeString(yaml, text.replace(field, "{ name: Amount, value: Amount, requiredClaims: [finance.amounts] }"));
        var restricted = Definitions.loadDomain(copy.resolve("domains/finance"), "finance", "csharp", "http://localhost:1");
        assertNotEquals(domain.fingerprint(), restricted.fingerprint());
        var provider = new MemoryDomain(restricted);
        var without = provider.execute("ListInvoices", null, "2026-12-11", new CallerClaimsResolver.CallerContext("dev-tenant", Set.of("finance.read")));
        assertFalse(without.rows().get(0).values().containsKey("Amount"));
        var with = provider.execute("ListInvoices", null, "2026-12-11",
                new CallerClaimsResolver.CallerContext("dev-tenant", Set.of("finance.read", "finance.amounts")));
        assertTrue(with.rows().get(0).values().containsKey("Amount"));
    }
}
