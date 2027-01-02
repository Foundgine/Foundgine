package com.foundgine.federation;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Executes the suite C conditions that the in-process Customer360 federation can really produce.
 * The scenario files give every request the same placeholder text, so each check supplies its own requests.
 * Checks equivalence and fail-closed behaviour, not result correctness or canonical semantics.
 * Scenarios without a check here are listed as NOT_RUN. Exit code 1 means a check failed.
 *
 * <p>Usage: {@code IntegrityHarness <repository root>}
 */
public final class IntegrityHarness {
    private IntegrityHarness() {}

    private static final String AS_OF = "2026-12-11";
    private static final String BASE = "Find customers with invoices";

    private enum Fault { NONE, STALE_FINGERPRINT, FAIL_SECOND_CALL }

    private static final class Probe {
        int calls;
        Fault fault = Fault.NONE;
        Set<String> claims; // null: the caller's real claims
        String tenant;      // null: the caller's real tenant
    }

    private static Definitions.Federation federation;

    public static void main(String[] args) throws Exception {
        federation = Definitions.load(Path.of(args[0]).resolve("codegen/input/Customer360/definitions"));
        var checks = new LinkedHashMap<String, Supplier<String>>();
        checks.put("DET-001", () -> same(BASE, "Find clients with invoices"));
        checks.put("DET-002", () -> same("customers with overdue invoices and open tickets", "customers with open tickets and overdue invoices"));
        checks.put("DET-003", () -> same(BASE, "FIND CUSTOMERS WITH INVOICES"));
        checks.put("DET-004", () -> same(BASE, "Find customers, with invoices!"));
        checks.put("DET-005", () -> same(BASE, "Find customer with invoice"));
        checks.put("DET-009", () -> same(BASE, BASE));
        checks.put("DET-010", () -> same("customers with overdue invoices", "customers with overdue invoices"));
        checks.put("DET-014", () -> different("invoices with amount over 100", "invoices with amount over 200"));
        checks.put("DET-015", () -> different(BASE, "Find customers with open tickets"));
        checks.put("DET-019", () -> revoked());
        checks.put("EXE-011", () -> failsClosed(Fault.STALE_FINGERPRINT, BASE));
        checks.put("EXE-013", () -> revoked());
        checks.put("EXE-014", () -> otherTenant());
        checks.put("EXE-016", () -> same(BASE, BASE));
        checks.put("EXE-017", () -> same(BASE, BASE));
        checks.put("EXE-018", () -> failsClosed(Fault.FAIL_SECOND_CALL, "customers with overdue invoices and open tickets"));

        int failed = 0;
        for (var check : checks.entrySet()) {
            String problem;
            try {
                problem = check.getValue().get();
            } catch (RuntimeException e) {
                problem = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            if (problem != null) failed++;
            System.out.println(check.getKey() + (problem == null ? " OUTCOME_OK" : " FAIL " + problem));
        }
        System.out.println("checked " + checks.size() + ", failed " + failed + ", NOT_RUN " + (100 - checks.size()));
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Each ask builds a new orchestrator, so nothing is carried between runtime contexts. */
    private static Orchestrator.Outcome ask(Probe probe, String text) {
        var real = DomainEndpoint.developmentCallerResolver(federation);
        CallerClaimsResolver resolver = new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String token) { return resolve(token).claims(); }
            @Override public CallerContext resolve(String token) {
                var c = real.resolve(token);
                return new CallerContext(probe.tenant == null ? c.tenant() : probe.tenant, probe.claims == null ? c.claims() : probe.claims);
            }
        };
        List<DomainEndpoint> endpoints = federation.domains().stream()
                .map(d -> wrap(probe, DomainEndpoint.inProcess(new MemoryDomain(d), resolver))).toList();
        return GeneratedFederationCatalog.createOrchestrator(federation, endpoints, resolver)
                .ask(GeneratedFederationCatalog.DEFAULT_TARGET, text, federation.callerByName("analyst").token(), AS_OF);
    }

    private static DomainEndpoint wrap(Probe probe, DomainEndpoint inner) {
        return new DomainEndpoint() {
            @Override public String domain() { return inner.domain(); }
            @Override public DomainMetadata metadata() { return inner.metadata(); }
            @Override public MemoryDomain.Response execute(String capability, List<String> ids, String asOf, String token) {
                return through(() -> inner.execute(capability, ids, asOf, token));
            }
            @Override public MemoryDomain.Response executePage(String capability, String asOf, String token, String after, int limit) {
                return through(() -> inner.executePage(capability, asOf, token, after, limit));
            }
            @Override public MemoryDomain.Response executeFiltered(String capability, String asOf, String token, String after, int limit,
                                                                   List<RecordFilters.FieldFilter> filters) {
                return through(() -> inner.executeFiltered(capability, asOf, token, after, limit, filters));
            }
            private MemoryDomain.Response through(Supplier<MemoryDomain.Response> call) {
                probe.calls++;
                if (probe.fault == Fault.FAIL_SECOND_CALL && probe.calls == 2) throw new IllegalStateException("injected domain failure");
                var r = call.get();
                return probe.fault == Fault.STALE_FINGERPRINT
                        ? new MemoryDomain.Response(r.domain(), r.capability(), "stale", r.rows()) : r;
            }
        };
    }

    private static String signature(Orchestrator.Outcome o) {
        return o.plan().steps().stream().map(s -> (s.excluded() ? "not " : "") + (s.alternative() ? "or " : "") + s.domain() + "." + s.capability())
                .sorted().toList() + " " + o.plan().filters() + " " + o.plan().threshold();
    }

    private static String same(String first, String second) {
        var a = ask(new Probe(), first);
        var b = ask(new Probe(), second);
        if (!a.status().equals("COMPLETED")) return "first request was " + a.status() + ": " + a.message();
        if (!b.status().equals("COMPLETED")) return "second request was " + b.status() + ": " + b.message();
        if (!signature(a).equals(signature(b))) return "plans differ: " + signature(a) + " / " + signature(b);
        return a.rows().equals(b.rows()) ? null : "rows differ";
    }

    private static String different(String first, String second) {
        var a = ask(new Probe(), first);
        var b = ask(new Probe(), second);
        if (!a.status().equals("COMPLETED") || !b.status().equals("COMPLETED")) return "statuses " + a.status() + " / " + b.status();
        return signature(a).equals(signature(b)) ? "signature did not change: " + signature(a) : null;
    }

    /** Allowed once, then every claim is withdrawn: the next request must be denied without a domain call. */
    private static String revoked() {
        var before = ask(new Probe(), BASE);
        if (!before.status().equals("COMPLETED")) return "baseline was " + before.status();
        var probe = new Probe();
        probe.claims = Set.of();
        var after = ask(probe, BASE);
        if (!after.status().equals("DENIED")) return "expected DENIED, got " + after.status();
        return probe.calls == 0 && after.rows().isEmpty() ? null : "dispatched " + probe.calls + " time(s)";
    }

    private static String otherTenant() {
        var probe = new Probe();
        probe.tenant = "another-tenant";
        var o = ask(probe, BASE);
        if (!o.status().equals("DENIED")) return "expected DENIED, got " + o.status() + " with " + o.rows().size() + " row(s)";
        return o.rows().isEmpty() ? null : "rows disclosed";
    }

    private static String failsClosed(Fault fault, String text) {
        var probe = new Probe();
        probe.fault = fault;
        try {
            var o = ask(probe, text);
            return o.status().equals("COMPLETED") ? "completed despite " + fault : null;
        } catch (IllegalStateException expected) {
            return probe.calls == 0 ? "failed before the fault was reached: " + expected.getMessage() : null;
        }
    }
}
