package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Verifies that the sample host consumes the shared Foundgine.Runtime federation plan directly. */
class FederationRuntimePlanTest {
    @Test
    void loadsTheCanonicalCustomer360FederationDeclarationOnce() {
        var definitions = Definitions.load(Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());
        var plan = definitions.runtimePlan();
        var federation = plan.federation();

        assertEquals(5, federation.domains().size());
        assertEquals(1, federation.identities().size());
        assertEquals(4, federation.identities().get(0).anchors().size());
        assertEquals(6, federation.relationships().size());
        assertEquals("customer-health", federation.workflows().get(0).name());
        assertEquals(18, federation.workflows().get(0).outputFields().size());
        assertSame(federation.identities(), definitions.identities());
        assertSame(federation.relationships(), definitions.relationships());
        assertSame(federation.workflows(), definitions.workflows());
        assertEquals(1, definitions.identities().size());
        assertEquals(4, definitions.identities().get(0).anchors().size());
        assertEquals("customer-health", definitions.workflows().get(0).name());
        assertEquals(5, plan.domains().size());
        assertTrue(plan.domains().stream().anyMatch(domain -> domain.id().equals("commerce")
                && domain.models().stream().anyMatch(model -> model.name().equals("Order"))));
        assertTrue(plan.domains().stream().anyMatch(domain -> domain.id().equals("finance")
                && domain.models().stream().anyMatch(model -> model.name().equals("BillingAccount"))));
        assertTrue(plan.domains().stream().anyMatch(domain -> domain.id().equals("customer-health")
                && domain.models().stream().anyMatch(model -> model.name().equals("CustomerHealth"))));
    }
    @Test
    void authorizationPreflightDeniesBeforeAnyDomainExecution() {
        var definitions = Definitions.load(Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var endpoints = definitions.domains().stream().<DomainEndpoint>map(domain -> {
            var delegate = DomainEndpoint.inProcess(new MemoryDomain(domain), DomainEndpoint.developmentCallerResolver(definitions));
            return new DomainEndpoint() {
                @Override public String domain() { return delegate.domain(); }
                @Override public DomainMetadata metadata() { return delegate.metadata(); }
                @Override public MemoryDomain.Response execute(String capability, java.util.List<String> identities, String asOf, String token) {
                    calls.incrementAndGet();
                    return delegate.execute(capability, identities, asOf, token);
                }
            };
        }).toList();

        var orchestrator = new Orchestrator(definitions, endpoints, token -> java.util.Set.of());
        var analyst = definitions.callerByName("analyst");
        var outcome = orchestrator.ask("customer-health", "Show me customers with overdue invoices.", analyst.token(), "2026-12-11");

        assertEquals("DENIED", outcome.status());
        assertTrue(outcome.plan().planned(), "planning succeeds before authorization is evaluated");
        assertEquals(0, calls.get(), "authorization must be checked for every planned step before calling any domain");
    }

}
