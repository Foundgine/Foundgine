package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Counts, averages, name presence and daylight saving dates, checked against the plain listings. */
class ComputedRequestTest {
    private static final Definitions.Federation F = Definitions.load(
            Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());

    private static Orchestrator.Outcome ask(String intent) {
        var endpoints = F.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), F)).toList();
        return new Orchestrator(F, endpoints).ask("customer-health", intent, F.callerByName("analyst").token(), "2026-12-11");
    }

    @Test void ticketCountMatchesTheListing() {
        assertEquals(Integer.toString(ask("Find tickets").rows().size()),
                ask("Number of customer tickets").rows().get(0).get("Count"));
    }

    @Test void averageMatchesTheListing() {
        var invoices = ask("Find invoices").rows();
        var total = invoices.stream().map(r -> new BigDecimal(r.get("Amount").toString())).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(total.divide(BigDecimal.valueOf(invoices.size()), 2, RoundingMode.HALF_UP).toPlainString(),
                ask("Average invoice amount").rows().get(0).get("AverageAmount"));
    }

    @Test void orderCountsCoverEveryCustomerAndAddUp() {
        var outcome = ask("Customer order count");
        assertEquals(ask("Find customers").rows().size(), outcome.rows().size());
        var field = outcome.plan().summary().field();
        assertEquals(ask("Find orders").rows().size(),
                outcome.rows().stream().mapToInt(r -> Integer.parseInt(r.get(field).toString())).sum());
    }

    @Test void everyCustomerHasAName() {
        assertTrue(ask("Customers whose name is missing").rows().isEmpty());
        assertEquals(ask("Find customers").rows().size(), ask("Customers whose name is present").rows().size());
    }

    @Test void daylightSavingDatesComeFromTheTimeZoneRules() {
        for (var change : List.of(List.of("starts", "2026-09-27"), List.of("ends", "2026-04-05"))) {
            var filters = ask("Orders on the day daylight saving " + change.get(0) + " in Auckland in 2026").plan().filters();
            assertTrue(filters.toString().contains(change.get(1)), filters.toString());
        }
    }
}
