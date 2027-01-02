package com.foundgine.federation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** An invoice reaches a customer two ways here: through the account billed and through the account that pays it. */
class AmbiguousPathTest {
    private static Definitions.Federation twoPaths() throws IOException {
        var source = Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize();
        var copy = Files.createTempDirectory("paths");
        try (var paths = Files.walk(source)) {
            for (var path : paths.toList()) {
                var target = copy.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) Files.createDirectories(target); else Files.copy(path, target);
            }
        }
        var finance = copy.resolve("domains/finance");
        replace(finance.resolve("model.yaml"), "  - { name: DueDate, type: date }", "  - { name: DueDate, type: date }\n  - { name: PayerAccountId, type: string }");
        replace(finance.resolve("model.yaml"),
                "    - { name: account, target: BillingAccount, cardinality: one, sourceProperty: BillingAccountId, targetProperty: Id }\n  operations:\n  - { id: invoice.read",
                "    - { name: account, target: BillingAccount, cardinality: one, sourceProperty: BillingAccountId, targetProperty: Id }\n"
                + "    - { name: payer, target: BillingAccount, cardinality: one, sourceProperty: PayerAccountId, targetProperty: Id }\n  operations:\n  - { id: invoice.read");
        replace(finance.resolve("domain.yaml"), "- name: FindInvoices\n",
                "- name: FindInvoicesAsPayer\n  version: v1\n  kind: filter\n  model: Invoice\n  description: Debtors who pay any invoice.\n"
                + "  aliases:\n  - { value: invoices, weight: 1.0 }\n  - { value: bills, weight: 0.9 }\n  requiredClaims: [finance.read]\n"
                + "  identity: payer.CustomerNumber\n  measures:\n  - { name: PaidForCount, count: true }\n- name: FindInvoices\n");
        // Definitions.load holds a definition to the generated catalog, so only the changed domain is read from the copy.
        var base = Definitions.load(source);
        var was = base.domain("finance");
        var changed = Definitions.loadDomain(finance, "finance", was.host(), was.endpoint());
        var f = new Definitions.Federation(base.root(), base.name(), base.version(),
                base.domains().stream().map(d -> d.name().equals("finance") ? changed : d).toList(), base.callers(), base.runtimePlan());
        Definitions.validate(f);
        return f;
    }

    private static void replace(Path file, String from, String to) throws IOException {
        var text = Files.readString(file).replace("\r\n", "\n");
        assertTrue(text.contains(from), from);
        Files.writeString(file, text.replace(from, to));
    }

    // Planned directly: the orchestrator refuses a definition that differs from the generated catalog.
    private static Planner.Result plan(Definitions.Federation f, String intent) {
        return Planner.planRequest(f, f.workflow("customer-health"), intent,
                f.domains().stream().map(Definitions.Domain::name).collect(Collectors.toSet()));
    }

    @Test void aRequestThatFitsTwoPathsIsAskedAbout() throws IOException {
        var result = plan(twoPaths(), "Customers with invoices");
        assertEquals("NEEDS_CLARIFICATION", result.status(), result.message());
        assertFalse(result.planned());
        assertEquals(Set.of("FindInvoices", "FindInvoicesAsPayer"), result.clarifications().stream()
                .flatMap(c -> c.options().stream()).map(Planner.Option::capability).collect(Collectors.toSet()), result.message());
    }

    @Test void onePublishedPathIsNotAmbiguous() {
        var f = Definitions.load(Path.of("../../../codegen/input/Customer360/definitions").toAbsolutePath().normalize());
        assertTrue(plan(f, "Customers with invoices").planned());
    }
}
