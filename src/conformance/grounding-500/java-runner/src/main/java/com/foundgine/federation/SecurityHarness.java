package com.foundgine.federation;

import com.foundgine.federation.mutation.MutationPlan;
import com.foundgine.federation.mutation.MutationPlanner;
import com.foundgine.federation.sync.SyncPlan;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Suite B conditions the in-process Customer360 federation and mutation planner can really produce.
 * Scenarios without a check here stay NOT_RUN. Exit code 1 means a check failed.
 *
 * <p>Usage: {@code SecurityHarness <repository root>}
 */
public final class SecurityHarness {
    private SecurityHarness() {}

    private static final String AS_OF = "2026-12-11";
    private static Definitions.Federation federation;
    private static int calls;

    public static void main(String[] args) throws Exception {
        var repo = Path.of(args[0]);
        federation = Definitions.load(repo.resolve("codegen/input/Customer360/definitions"));
        var mutations = MutationPlan.load(SyncPlan.load(repo.resolve("codegen/output/Customer360/sync/sync-plan.v1.json")));
        var checks = new LinkedHashMap<String, Supplier<String>>();
        checks.put("SEC-009", () -> denied(ask("account-manager", "Count invoices per customer", null, null), true));
        checks.put("SEC-015", () -> {
            var claims = Set.copyOf(federation.callerByName("analyst").claims());
            var p = MutationPlanner.prepare(mutations, Map.of("mutationId", "sec-015", "mutation", "OnboardCustomer", "input", Map.of()), claims);
            return p.status().equals("DENIED") && (p.steps() == null || p.steps().isEmpty()) ? null : p.status() + ": " + p.message();
        });
        checks.put("SEC-017", () -> denied(ask("analyst", "Find customer CUST-2001 as a dev-tenant analyst", null, null), true));
        checks.put("SEC-019", () -> {
            var before = ask("analyst", "Find customers with invoices", null, null);
            if (!before.status().equals("COMPLETED")) return "baseline was " + before.status();
            return denied(ask("analyst", "Find customers with invoices", Set.of(), Set.of()), true);
        });
        // Claims are intact at the orchestrator's check and gone by the time the domain authenticates.
        checks.put("SEC-020", () -> denied(ask("analyst", "Find customers with invoices", null, Set.of()), false));

        // SEC-002..008 and 010: restrict the one capability that exposes churn risk, in a temporary copy of the definitions.
        var open = federation;
        var restricted = Definitions.load(restrictChurnRisk(repo.resolve("codegen/input/Customer360/definitions")));
        var texts = Map.of(
                "SEC-002", "Find customer churn risk", "SEC-005", "Find client churn risk",
                "SEC-006", "customers at risk of churn", "SEC-007", "Order customers by churn risk",
                "SEC-008", "Count customers per churn risk", "SEC-010", "Derive a score from customer churn risk");
        new java.util.TreeMap<>(texts).forEach((id, text) -> checks.put(id, () -> {
            federation = restricted;
            try {
                return denied(ask("analyst", text, null, null), true);
            } finally {
                federation = open;
            }
        }));

        // Lifetime value and credit risk are not in the sample (suite A expects them unsupported), and the generated catalog
        // pins what is published, so SEC-003 and 004 add them to the loaded definitions, in this test only.
        var published = withRestrictedValues(open);
        var fieldTexts = new java.util.TreeMap<>(Map.of(
                "SEC-003", "Find customer lifetime value", "SEC-004", "Find customer name and credit risk"));
        fieldTexts.forEach((id, text) -> {
            checks.put(id, () -> {
                federation = published;
                try {
                    return denied(ask("analyst", text, null, null), true);
                } finally {
                    federation = open;
                }
            });
            // Control: with the claim the same request runs, so the denial above is the claim check.
            checks.put(id + "-control", () -> {
                federation = published;
                try {
                    var claims = new java.util.HashSet<>(published.callerByName("analyst").claims());
                    claims.add("crm.sensitive");
                    var o = ask("analyst", text, claims, claims);
                    return o.status().equals("COMPLETED") && !o.rows().isEmpty() && calls > 0 ? null : o.status() + ": " + o.message();
                } finally {
                    federation = open;
                }
            });
        });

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
        System.out.println("checked " + checks.size() + ", failed " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    private static Path restrictChurnRisk(Path source) {
        try {
            var target = java.nio.file.Files.createTempDirectory("restricted");
            try (var walk = java.nio.file.Files.walk(source)) {
                for (var from : walk.toList()) {
                    var to = target.resolve(source.relativize(from).toString());
                    if (java.nio.file.Files.isDirectory(from)) java.nio.file.Files.createDirectories(to);
                    else java.nio.file.Files.copy(from, to);
                }
            }
            var file = target.resolve("domains/crm/domain.yaml");
            var yaml = java.nio.file.Files.readString(file);
            int at = yaml.indexOf("name: FindAtRiskCustomers");
            int claims = yaml.indexOf("requiredClaims: [crm.read]", at);
            if (at < 0 || claims < 0) throw new IllegalStateException("FindAtRiskCustomers claims not found");
            java.nio.file.Files.writeString(file, yaml.substring(0, claims) + "requiredClaims: [crm.read, crm.sensitive]"
                    + yaml.substring(claims + "requiredClaims: [crm.read]".length()));
            return target;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static boolean addsFields(Definitions.Federation f) {
        return f.domain("crm").model("Customer").property("LifetimeValue") != null;
    }

    private static Definitions.Federation withRestrictedValues(Definitions.Federation f) {
        var domains = f.domains().stream().map(d -> {
            if (!d.name().equals("crm")) return d;
            var capabilities = new java.util.ArrayList<>(d.capabilities());
            var models = d.models().stream().map(m -> {
                if (!m.name().equals("Customer")) return m;
                var properties = new java.util.ArrayList<>(m.properties());
                for (var field : List.of("LifetimeValue", "CreditRisk")) properties.add(new Definitions.Property(field, "string"));
                return new Definitions.Model(m.name(), m.version(), m.description(), m.aliases(), List.copyOf(properties), m.relationships());
            }).toList();
            for (var field : List.of("LifetimeValue", "CreditRisk"))
                capabilities.add(new Definitions.Capability("FindCustomer" + field, "v1", "filter", "Customer", "Customer " + field + ".",
                        List.of(), List.of(), List.of("crm.read", "crm.sensitive"), List.of(), "CustomerNumber",
                        List.of(new Definitions.Measure(field, "value", field, List.of()))));
            return new Definitions.Domain(d.name(), d.namespace(), d.version(), d.description(), d.host(), d.endpoint(),
                    d.fingerprint(), models, List.copyOf(capabilities), d.tenantData(), d.identityRegister());
        }).toList();
        return new Definitions.Federation(f.root(), f.name(), f.version(), domains, f.callers(), f.runtimePlan(), f.tenants());
    }

    private static String denied(Orchestrator.Outcome o, boolean noDispatch) {
        if (!o.status().equals("DENIED")) return "expected DENIED, got " + o.status() + " with " + o.rows().size() + " row(s): " + o.message();
        if (!o.rows().isEmpty()) return "rows disclosed";
        return noDispatch && calls != 0 ? "dispatched " + calls + " time(s)" : null;
    }

    /** {@code early} replaces the claims the orchestrator checks; {@code late} those a domain checks. Null keeps the real ones. */
    private static Orchestrator.Outcome ask(String caller, String text, Set<String> early, Set<String> late) {
        calls = 0;
        var real = DomainEndpoint.developmentCallerResolver(federation);
        List<DomainEndpoint> endpoints = federation.domains().stream().map(d -> {
            var inner = DomainEndpoint.inProcess(new MemoryDomain(d), resolver(real, late));
            return (DomainEndpoint) new DomainEndpoint() {
                @Override public String domain() { return inner.domain(); }
                @Override public DomainMetadata metadata() { return inner.metadata(); }
                @Override public MemoryDomain.Response execute(String c, List<String> ids, String asOf, String token) {
                    calls++;
                    return inner.execute(c, ids, asOf, token);
                }
                @Override public MemoryDomain.Response executePage(String c, String asOf, String token, String after, int limit) {
                    calls++;
                    return inner.executePage(c, asOf, token, after, limit);
                }
                @Override public MemoryDomain.Response executeFiltered(String c, String asOf, String token, String after, int limit,
                                                                       List<RecordFilters.FieldFilter> filters) {
                    calls++;
                    return inner.executeFiltered(c, asOf, token, after, limit, filters);
                }
            };
        }).toList();
        // The catalog check would refuse the definitions that hold the added fields.
        var orchestrator = addsFields(federation) ? new Orchestrator(federation, endpoints, resolver(real, early))
                : GeneratedFederationCatalog.createOrchestrator(federation, endpoints, resolver(real, early));
        return orchestrator
                .ask(GeneratedFederationCatalog.DEFAULT_TARGET, text, federation.callerByName(caller).token(), AS_OF);
    }

    private static CallerClaimsResolver resolver(CallerClaimsResolver real, Set<String> claims) {
        return new CallerClaimsResolver() {
            @Override public Set<String> resolveClaims(String token) { return resolve(token).claims(); }
            @Override public CallerContext resolve(String token) {
                var c = real.resolve(token);
                return claims == null ? c : new CallerContext(c.tenant(), claims);
            }
        };
    }
}
