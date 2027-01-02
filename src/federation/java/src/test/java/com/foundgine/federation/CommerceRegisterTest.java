package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** "Without orders" must not list a customer Commerce has never heard of. */
class CommerceRegisterTest {
    // Commerce without an account for CUST-1004. Definitions.load holds a definition to the generated catalog,
    // so only the changed domain is read from the copy.
    private static Definitions.Federation withoutAccount(String customer) throws IOException {
        var source = Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize();
        var copy = Files.createTempDirectory("commerce");
        try (var paths = Files.list(source.resolve("domains/commerce"))) {
            for (var path : paths.toList()) Files.copy(path, copy.resolve(path.getFileName().toString()));
        }
        var data = copy.resolve("data.yaml");
        var lines = Files.readAllLines(data);
        assertTrue(lines.removeIf(l -> l.contains("CustomerNumber: " + customer + ", DisplayName")));
        Files.write(data, lines);
        var base = Definitions.load(source);
        var was = base.domain("commerce");
        var changed = Definitions.loadDomain(copy, "commerce", was.host(), was.endpoint());
        return new Definitions.Federation(base.root(), base.name(), base.version(),
                base.domains().stream().map(d -> d.name().equals("commerce") ? changed : d).toList(), base.callers(), base.runtimePlan());
    }

    @Test void anUnknownCustomerIsNotReportedAsHavingNoOrders() throws IOException {
        var federation = withoutAccount("CUST-1004");
        var endpoints = federation.domains().stream()
                .map(d -> DomainEndpoint.inProcess(new MemoryDomain(d), DomainEndpoint.developmentCallerResolver(federation))).toList();
        var outcome = new Orchestrator(federation, endpoints, DomainEndpoint.developmentCallerResolver(federation))
                .ask(GeneratedFederationCatalog.WORKFLOW_NAME, "Show me customers without orders.",
                        federation.callerByName("analyst").token(), "2026-12-11");

        assertEquals("COMPLETED", outcome.status(), outcome.message());
        var listed = outcome.rows().stream().map(r -> r.values().toString()).toList().toString();
        assertFalse(listed.contains("CUST-1004"), listed);
        assertTrue(listed.contains("CUST-1005"), listed);
        var commerce = outcome.coverage().stream().filter(c -> c.domain().equals("commerce")).findFirst().orElseThrow();
        assertEquals(java.util.List.of("CUST-1004"), commerce.unrecognised());
    }
}
