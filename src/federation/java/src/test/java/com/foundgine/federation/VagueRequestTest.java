package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A word with no published meaning is asked about by name, and nothing is read. */
class VagueRequestTest {
    private static final Definitions.Federation F = Definitions.load(
            Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());

    private static Orchestrator.Outcome ask(String intent) {
        var endpoints = F.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), F)).toList();
        return new Orchestrator(F, endpoints).ask("customer-health", intent, F.callerByName("analyst").token(), "2026-12-11");
    }

    @Test void theQuestionNamesWhatIsMissing() {
        Map.of("Find customers with frequent tickets", "how many", "Find recent customers", "counts as recent",
                "Find customer accounts", "billing accounts").forEach((intent, words) -> {
            var outcome = ask(intent);
            assertEquals("NEEDS_CLARIFICATION", outcome.status(), intent);
            assertTrue(outcome.message().contains(words), outcome.message());
            assertTrue(outcome.rows().isEmpty(), intent);
        });
    }

    @Test void requestsOutsideTheDataStayRefused() {
        for (var intent : List.of("Find recent products", "Find frequent flyers"))
            assertEquals("UNSUPPORTED", ask(intent).status(), intent);
    }
}
