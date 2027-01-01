package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** "invoices with amount over 100" returns exactly the matching records, and nothing when not fully understood. */
class RecordFilterTest {
    private static final Definitions.Federation F = Definitions.load(
            Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());

    private static Orchestrator orchestrator() {
        return new Orchestrator(F, F.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), F)).toList());
    }

    private static String token() { return F.callerByName("analyst").token(); }

    private static List<String> ids(String intent) {
        var outcome = orchestrator().ask("customer-health", intent, token(), "2026-12-11");
        assertEquals("COMPLETED", outcome.status(), intent);
        return outcome.rows().stream().map(r -> String.valueOf(r.get("Id"))).sorted().toList();
    }

    private static List<String> invoices(int... numbers) {
        return java.util.Arrays.stream(numbers).mapToObj(n -> "INV-" + n).toList();
    }

    @Test void amountComparisonsReturnTheMatchingInvoices() {
        assertEquals(invoices(1, 2, 3, 4, 5, 7), ids("Invoices with amount greater than 100"));
        assertEquals(invoices(1, 2, 3, 4, 5, 6, 7), ids("Invoices with amount no less than 100"));
        assertEquals(invoices(6), ids("Invoices with amount no more than 100"));
        assertEquals(invoices(), ids("Invoices with amount less than 100"));
        assertEquals(invoices(1, 2, 3, 4, 5, 7), ids("Invoices with amount not equal to 100"));
        assertEquals(invoices(3, 6, 7), ids("Invoices with amount between 100 and 500"));
        assertEquals(invoices(1, 2, 4, 5), ids("Invoices with amount outside 100 to 500"));
    }

    @Test void datesAreReadRelativeToTheRequestDate() {
        assertEquals(invoices(1, 2, 4, 5, 6), ids("Invoices due before 2026-12-01"));
        assertEquals(invoices(3), ids("Invoices due after 2026-12-01"));
        assertEquals(invoices(3), ids("Invoices due next month"));
        assertEquals(List.of("ORD-1001", "ORD-1003"), ids("Orders created last month"));
        assertEquals(List.of("ORD-1002", "ORD-1004"), ids("Orders created last week"));
    }

    @Test void impossibleConditionsAreAskedAbout() {
        for (var intent : List.of("Tickets whose status is open and closed", "Invoices with amount greater than 100 and less than 50",
                "Invoices with amount exactly 100 and greater than 200"))
            assertEquals("NEEDS_CLARIFICATION", orchestrator().ask("customer-health", intent, token(), "2026-12-11").status(), intent);
    }

    @Test void aRequestThatIsNotFullyUnderstoodDoesNotListRecords() {
        for (var intent : List.of("Invoices with amount greater than 100 for Acme", "Invoices with amount outside 500 to 100",
                "Tickets whose status is not open and closed", "Orders due next month", "Invoices due before 2026-02-30"))
            assertFalse(orchestrator().ask("customer-health", intent, token(), "2026-12-11").plan().records(), intent);
    }

    @Test void aFilterNeedsTheDomainsReadClaim() {
        var outcome = orchestrator().ask("customer-health", "Invoices with amount greater than 100",
                F.callerByName("account-manager").token(), "2026-12-11");
        assertEquals("DENIED", outcome.status());
        assertTrue(outcome.rows().isEmpty());
    }

    @Test void theDomainRejectsMalformedFilters() {
        var finance = new MemoryDomain(F.domain("finance"));
        var caller = new CallerClaimsResolver.CallerContext("dev-tenant", Set.of("finance.read"));
        for (var filter : List.of(new RecordFilters.FieldFilter("Amount", "like", List.of("1")),
                new RecordFilters.FieldFilter("Amount", "between", List.of("1")),
                new RecordFilters.FieldFilter("Amount", "gt", List.of("many")),
                new RecordFilters.FieldFilter("Status", "gt", List.of("open")),
                new RecordFilters.FieldFilter("Missing", "eq", List.of("1"))))
            assertThrows(IllegalArgumentException.class,
                    () -> finance.execute("ListInvoices", null, "2026-12-11", caller, null, 10, List.of(filter)), filter.toString());
    }

    @Test void filteredPagesFollowTheCursorAndStayWithTheirRequest() {
        var intent = "Invoices with amount greater than 100";
        var seen = new java.util.ArrayList<Object>();
        String cursor = null;
        do {
            var page = orchestrator().ask("customer-health", intent, token(), "2026-12-11", 4, cursor);
            page.rows().forEach(r -> seen.add(r.get("Id")));
            cursor = page.nextCursor();
        } while (cursor != null && seen.size() < 20);
        assertEquals(invoices(1, 2, 3, 4, 5, 7), seen);
        var first = orchestrator().ask("customer-health", intent, token(), "2026-12-11", 1, null).nextCursor();
        assertThrows(IllegalArgumentException.class,
                () -> orchestrator().ask("customer-health", "Find invoices", token(), "2026-12-11", 1, first));
    }

    @Test void aRecordFieldReturnsOnlyTheIdAndThatField() {
        var outcome = orchestrator().ask("customer-health", "Invoice amount", token(), "2026-12-11");
        assertEquals("COMPLETED", outcome.status());
        assertEquals(7, outcome.rows().size());
        assertTrue(outcome.rows().stream().allMatch(r -> r.keySet().equals(Set.of("Id", "Amount"))), outcome.rows().toString());
    }

    @Test void aRecordFieldNeedsTheDomainsReadClaim() {
        var outcome = orchestrator().ask("customer-health", "Invoice amount", F.callerByName("account-manager").token(), "2026-12-11");
        assertEquals("DENIED", outcome.status());
        assertTrue(outcome.rows().isEmpty());
    }

    private static java.util.Set<String> customers(String intent) {
        var outcome = orchestrator().ask("customer-health", intent, token(), "2026-12-11");
        assertEquals("COMPLETED", outcome.status(), intent);
        return outcome.rows().stream().map(Object::toString).collect(java.util.stream.Collectors.toSet());
    }

    @Test void countsSplitTheCustomersWithInvoices() {
        var any = customers("Customers with at least one invoice");
        var one = customers("Customers with exactly one invoice");
        var several = customers("Customers with multiple invoices");
        assertEquals(customers("Customers with invoices"), any);
        assertEquals(customers("Customers with at least two invoices"), several);
        assertTrue(java.util.Collections.disjoint(one, several));
        var union = new java.util.HashSet<>(one);
        union.addAll(several);
        assertEquals(any, union);
        assertFalse(several.isEmpty());
    }

    @Test void countsThatWouldMissCustomersWithNoneAreRefused() {
        for (var intent : List.of("Customers with fewer than two invoices", "Customers with exactly 0 invoices"))
            assertNotEquals("COMPLETED", orchestrator().ask("customer-health", intent, token(), "2026-12-11").status(), intent);
    }

    @Test void otherWaysOfSayingWithoutReturnTheSameCustomers() {
        assertEquals(customers("Customers without invoices"), customers("Customers where no invoice exists"));
        assertEquals(customers("Customers without orders"), customers("Customers who never purchased"));
    }

    private static java.util.Set<String> matched(String intent) {
        return customers(intent).stream().map(row -> row.replaceAll(".*?(CUST-\\d+).*", "$1")).collect(java.util.stream.Collectors.toSet());
    }

    // Average invoice per customer: 1001 = 1000, 1002 = 450, 1003 = 3000, 1005 = 525.25, 1006 = 300.
    @Test void anAverageIsComparedExactly() {
        assertEquals(Set.of("CUST-1001", "CUST-1003", "CUST-1005"), matched("Customers whose average invoice exceeds 500"));
        assertEquals(Set.of("CUST-1001", "CUST-1003"), matched("Customers whose average invoice exceeds 525.25"));
    }

    @Test void aPaymentTotalCountsOnlySettledPayments() {
        // CUST-1001 has 1200 settled and 800 pending; CUST-1003's 3000 failed.
        var over = matched("Customers whose total payments exceed 1000");
        assertTrue(over.contains("CUST-1001"), over.toString());
        assertFalse(over.contains("CUST-1003"), over.toString());
        assertFalse(matched("Customers whose total payments exceed 1200").contains("CUST-1001"));
    }

    @Test void aStatusListMatchesAnyOfItsValues() {
        assertEquals(List.of("T-1", "T-2", "T-3", "T-4", "T-6"), ids("Tickets with status open or pending"));
        assertEquals(List.of("T-5"), ids("Tickets with status not open or pending"));
        assertEquals(ids("Tickets with status open or pending"), ids("Tickets whose status is open or pending"));
    }

    @Test void bracketsGroupAndWithOr() {
        var expected = new java.util.HashSet<>(matched("Customers with tickets"));
        expected.addAll(matched("Customers with orders"));
        expected.retainAll(matched("Customers with invoices"));
        assertEquals(expected, matched("Customers with invoices and (tickets or orders)"));
        assertEquals(expected, matched("Customers with (tickets or orders) and invoices"));
    }

    @Test void openOrPendingTicketsAreTheOpenTickets() {
        assertEquals(matched("Customers with open tickets"), matched("Customers with open or pending tickets"));
        // No capability means exactly "open or resolved", so it is not answered.
        assertNotEquals("COMPLETED", orchestrator().ask("customer-health", "Customers with open or resolved tickets", token(), "2026-12-11").status());
    }
}
