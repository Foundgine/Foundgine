package com.foundgine.federation;

import com.foundgine.workflow.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Commands:
 *   conformance <definitions> [--summary <file>]       run Scenarios.yml in-process; exit 1 on any failure
 *   ask <definitions> --caller <name> [--workflow <name>] [--as-of <date>] [--unavailable a,b] <intent>   (default: the first workflow)
 */
public final class FederationCli {
    private FederationCli() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) { usage(); System.exit(2); }
        var federation = Definitions.load(Path.of(args[1]));
        var runtimePlan = federation.runtimePlan();
        System.out.println("Foundgine.Runtime federation: " + runtimePlan.federation().domains().size()
                + " domains, " + runtimePlan.federation().identities().size() + " identities, "
                + runtimePlan.federation().relationships().size() + " relationships, "
                + runtimePlan.federation().workflows().size() + " workflows; fingerprint "
                + runtimePlan.configurationFingerprint());
        switch (args[0]) {
            case "conformance" -> System.exit(conformance(federation, option(args, "--summary")));
            case "ask", "ask-http" -> {
                var caller = federation.callerByName(required(args, "--caller"));
                if (caller == null) throw new IllegalArgumentException("unknown caller");
                var asOf = option(args, "--as-of") == null ? java.time.LocalDate.now().toString() : option(args, "--as-of");
                Orchestrator orchestrator;
                if (args[0].equals("ask-http")) {
                    var endpoints = federation.domains().stream().map(d -> (DomainEndpoint) new HttpDomainEndpoint(d.name(), java.net.URI.create(d.endpoint()))).toList();
                    orchestrator = GeneratedFederationCatalog.createOrchestrator(federation, endpoints, DomainEndpoint.developmentCallerResolver(federation));
                } else {
                    var unavailable = option(args, "--unavailable") == null ? List.<String>of() : List.of(option(args, "--unavailable").split(","));
                    orchestrator = inProcess(federation, unavailable);
                }
                var outcome = orchestrator.ask(option(args, "--workflow") == null ? GeneratedFederationCatalog.DEFAULT_TARGET : option(args, "--workflow"), args[args.length - 1], caller.token(), asOf,
                        option(args, "--limit") == null ? null : Integer.valueOf(option(args, "--limit")), option(args, "--cursor"));
                System.out.println(Json.canonical(toJson(outcome)));
                if (!outcome.status().equals("COMPLETED")) System.exit(1);
            }
            case "api" -> {
                // api <definitions> --service <service-id> --port <n> [--plan file]; the service's database variable (the plan's
                // database.environment, FOUNDGINE_SECRET_<ASSET>) is a JDBC URL. No default: every definition set names its own services and ports.
                var serviceId = required(args, "--service");
                var planFile = option(args, "--plan") != null ? option(args, "--plan") : "codegen/output/Customer360/sync/sync-plan.v1.json";
                var plan = com.foundgine.federation.sync.SyncPlan.load(java.nio.file.Path.of(planFile));
                var environment = (String) com.foundgine.federation.sync.SyncPlan.map(plan.service(serviceId).get("database")).get("environment");
                var jdbcUrl = System.getenv(environment);
                if (jdbcUrl == null || jdbcUrl.isBlank()) throw new IllegalArgumentException("set " + environment + " to a JDBC URL");
                var port = Integer.parseInt(required(args, "--port"));
                try (var connection = java.sql.DriverManager.getConnection(jdbcUrl)) {
                    com.foundgine.federation.sync.Migrator.migrate(connection, plan, serviceId); // idempotent, advisory-locked
                }
                var server = OwnerApiHost.start(new java.net.InetSocketAddress("127.0.0.1", port), plan, serviceId, jdbcUrl,
                        callerResolver(federation, args).admittingOnly(federation::admitsTenant));
                System.out.println("serving " + serviceId + " write API on port " + server.getAddress().getPort());
                Thread.currentThread().join();
            }
            case "serve" -> {
                var domainName = required(args, "--domain");
                var domain = federation.domain(domainName);
                if (domain == null || !domain.host().equals("java")) throw new IllegalArgumentException(domainName + " is not assigned to the Java host");
                var port = option(args, "--port") == null ? java.net.URI.create(federation.domains().stream().filter(d -> d.name().equals(domainName)).findFirst().orElseThrow().endpoint()).getPort() : Integer.parseInt(option(args, "--port"));
                if (port == 0) throw new IllegalArgumentException("--port is required for this domain");
                var server = DomainHttpHost.start(new java.net.InetSocketAddress("0.0.0.0", port), new MemoryDomain(domain),
                        callerResolver(federation, args).admittingOnly(federation::admitsTenant));
                System.out.println("Federation domain " + domainName + " listening on http://0.0.0.0:" + port);
                new java.util.concurrent.CountDownLatch(1).await();
            }
            default -> { usage(); System.exit(2); }
        }
    }

    public static Orchestrator inProcess(Definitions.Federation federation, List<String> unavailable) {
        return GeneratedFederationCatalog.createOrchestrator(federation, unavailable);
    }

    @SuppressWarnings("unchecked")
    static int conformance(Definitions.Federation federation, String summaryPath) throws Exception {
        var doc = (Map<String, Object>) Yaml.parse(Files.readString(federation.root().resolve("Scenarios.yml"), StandardCharsets.UTF_8));
        var asOf = (String) doc.get("asOf");
        // Scenarios.yml names what is specific to this federation: the row's identity field and the boundary probe.
        var identityField = (String) doc.get("identityField");
        var boundary = (Map<String, Object>) doc.get("boundary");
        var guarded = (String) boundary.get("domain");
        var probe = (String) boundary.get("intent");
        int failures = 0;
        var summary = new ArrayList<String>();
        for (var raw : (List<Object>) doc.get("scenarios")) {
            var s = (Map<String, Object>) raw;
            var id = (String) s.get("id");
            var expect = (Map<String, Object>) s.get("expect");
            var unavailable = s.get("unavailable") == null ? List.<String>of() : (List<String>) s.get("unavailable");
            var caller = federation.callerByName((String) s.get("caller"));
            var outcome = inProcess(federation, unavailable).ask(s.get("workflow") == null ? GeneratedFederationCatalog.DEFAULT_TARGET : (String) s.get("workflow"), (String) s.get("intent"), caller.token(), asOf);
            var problems = new ArrayList<String>();
            check(problems, "status", expect.get("status"), outcome.status());
            if (expect.containsKey("domains")) // the outcome lists domains alphabetically; the YAML may list them in any order
                check(problems, "domains", new TreeSet<>((List<String>) expect.get("domains")).stream().toList(), outcome.domains());
            if (expect.containsKey("identities"))
                check(problems, "identities", expect.get("identities"), outcome.rows().stream().map(r -> (String) r.get(identityField)).toList());
            if (expect.containsKey("unrecognised"))
                check(problems, "unrecognised", expect.get("unrecognised"), unrecognised(outcome));
            if (expect.containsKey("options"))
                check(problems, "options", new TreeSet<>((List<String>) expect.get("options")).stream().toList(), options(outcome));
            System.out.println((problems.isEmpty() ? "PASS " : "FAIL ") + id + " -> " + outcome.status() + " " + outcome.domains()
                    + (problems.isEmpty() ? "" : " " + problems) + " :: " + outcome.message());
            if (!problems.isEmpty()) failures++;
            summary.add(summarize(id, outcome));
        }
        // Prove the boundary domain (Scenarios.yml `boundary`) independently rejects a token even when the orchestrator preflight accepts it.
        var allClaims = federation.callers().stream().flatMap(c -> c.claims().stream()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        var endpoints = federation.domains().stream().map(d -> DomainEndpoint.inProcess(new MemoryDomain(d),
                d.name().equals(guarded) ? token -> java.util.Set.of() : DomainEndpoint.developmentCallerResolver(federation))).toList();
        var analyst = federation.callerByName((String) boundary.get("caller"));
        var boundaryOutcome = GeneratedFederationCatalog.createOrchestrator(federation, endpoints, token -> allClaims)
                .ask(GeneratedFederationCatalog.WORKFLOW_NAME, probe, analyst.token(), asOf);
        if (!boundaryOutcome.status().equals("DENIED")) {
            failures++;
            System.out.println("FAIL independent-domain-authorization -> expected DENIED but was " + boundaryOutcome.status());
        } else System.out.println("PASS independent-domain-authorization -> " + guarded + " rejected the caller at its own boundary");

        // Authorization is a federation-wide preflight: no domain may execute until every planned step is authorized.
        var executionCalls = new java.util.concurrent.atomic.AtomicInteger();
        var countingEndpoints = federation.domains().stream().<DomainEndpoint>map(domain -> {
            var inner = DomainEndpoint.inProcess(new MemoryDomain(domain), DomainEndpoint.developmentCallerResolver(federation));
            return new DomainEndpoint() {
                @Override public String domain() { return inner.domain(); }
                @Override public DomainMetadata metadata() { return inner.metadata(); }
                @Override public MemoryDomain.Response execute(String capability, List<String> identities, String date, String token) {
                    executionCalls.incrementAndGet();
                    return inner.execute(capability, identities, date, token);
                }
                @Override public MemoryDomain.Response executePage(String capability, String date, String token, String after, int limit) {
                    executionCalls.incrementAndGet();
                    return inner.executePage(capability, date, token, after, limit);
                }
                @Override public MemoryDomain.Response executeFiltered(String capability, String date, String token, String after, int limit,
                                                                       List<RecordFilters.FieldFilter> filters) {
                    executionCalls.incrementAndGet();
                    return inner.executeFiltered(capability, date, token, after, limit, filters);
                }
            };
        }).toList();
        var preflightOutcome = new Orchestrator(federation, countingEndpoints, token -> Set.of())
                .ask(GeneratedFederationCatalog.WORKFLOW_NAME, probe, analyst.token(), asOf);
        if (!preflightOutcome.status().equals("DENIED") || preflightOutcome.plan() == null || !preflightOutcome.plan().planned() || executionCalls.get() != 0) {
            failures++;
            System.out.println("FAIL authorization-preflight-before-execution -> status " + preflightOutcome.status() + ", executions " + executionCalls.get());
        } else System.out.println("PASS authorization-preflight-before-execution -> denied before any domain execution");

        if (summaryPath != null) Files.writeString(Path.of(summaryPath), String.join("\n", summary) + "\n", StandardCharsets.UTF_8);
        System.out.println(failures == 0 ? "All scenarios passed." : failures + " scenario(s) failed.");
        return failures == 0 ? 0 : 1;
    }

    static List<String> options(Orchestrator.Outcome o) {
        var set = new TreeSet<String>();
        if (o.plan() != null) o.plan().clarifications().forEach(c -> c.options().forEach(x -> set.add(x.domain() + "." + x.capability())));
        return List.copyOf(set);
    }

    /** Language-neutral one-line summary; the C# runner writes the same text for the same outcome. */
    @SuppressWarnings("unchecked")
    static String summarize(String id, Orchestrator.Outcome o) {
        var rows = new ArrayList<String>();
        for (var row : o.rows()) {
            var cells = new ArrayList<String>();
            row.forEach((k, v) -> cells.add(k + "=" + (v instanceof List<?> l ? String.join("/", (List<String>) l) : v)));
            rows.add(String.join(";", cells));
        }
        var steps = o.plan() == null ? List.<String>of() : o.plan().steps().stream().map(s -> s.id() + ":" + (s.excluded() ? "not " : s.alternative() ? "or " : "") + s.domain() + "." + s.capability()).toList();
        var gaps = unrecognised(o);
        return id + "|" + o.status() + "|" + String.join(",", steps) + "|" + String.join(",", options(o)) + "|" + String.join(" || ", rows)
                + (gaps.isEmpty() ? "" : "|unrecognised " + String.join(",", gaps));
    }

    static List<String> unrecognised(Orchestrator.Outcome o) {
        return o.coverage().stream().flatMap(c -> c.unrecognised().stream().map(x -> c.domain() + ":" + x)).toList();
    }

    static void check(List<String> problems, String what, Object expected, Object actual) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) problems.add(what + ": expected " + expected + " but was " + actual);
    }

    static Map<String, Object> toJson(Orchestrator.Outcome o) {
        var json = new LinkedHashMap<String, Object>();
        json.put("status", o.status());
        json.put("message", o.message());
        json.put("diagnostics", o.diagnostics());
        if (o.nextCursor() != null) json.put("nextCursor", o.nextCursor());
        // "recognised" is null for a domain with no register: it cannot tell unknown from none.
        json.put("coverage", o.coverage().stream().map(c -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("domain", c.domain()); m.put("asked", c.asked()); m.put("recognised", c.recognised()); m.put("unrecognised", c.unrecognised());
            return m;
        }).toList());
        if (o.plan() != null) {
            json.put("intentFingerprint", o.plan().intentFingerprint());
            var steps = new ArrayList<Object>();
            for (var s : o.plan().steps()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("id", s.id()); m.put("domain", s.domain()); m.put("capability", s.capability()); m.put("version", s.version());
                m.put("requirement", s.requirement()); m.put("dependsOn", s.dependsOn()); m.put("requiredClaims", s.requiredClaims());
                m.put("metadataFingerprint", s.metadataFingerprint());
                steps.add(m);
            }
            json.put("steps", steps);
            var clarifications = new ArrayList<Object>();
            for (var c : o.plan().clarifications()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("requirement", c.text());
                m.put("options", c.options().stream().map(x -> {
                    var option = new LinkedHashMap<String, Object>(); // Map.of rejects the null description of an undocumented capability
                    option.put("domain", x.domain()); option.put("capability", x.capability()); option.put("description", x.description());
                    return option;
                }).toList());
                clarifications.add(m);
            }
            json.put("clarifications", clarifications);
        }
        json.put("rows", o.rows());
        return json;
    }

    static String option(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) if (args[i].equals(name)) return args[i + 1];
        return null;
    }
    static String required(String[] args, String name) {
        var v = option(args, name);
        if (v == null) throw new IllegalArgumentException(name + " is required");
        return v;
    }
    /** Development tokens unless the JWT settings are given; real deployments pass all three (or the FEDERATION_* variables). */
    public static CallerClaimsResolver callerResolver(Definitions.Federation federation, String[] args) {
        var issuer = option(args, "--jwt-issuer") != null ? option(args, "--jwt-issuer") : System.getenv("FEDERATION_JWT_ISSUER");
        var audience = option(args, "--jwt-audience") != null ? option(args, "--jwt-audience") : System.getenv("FEDERATION_JWT_AUDIENCE");
        var jwks = option(args, "--jwks-uri") != null ? option(args, "--jwks-uri") : System.getenv("FEDERATION_JWKS_URI");
        if (issuer == null && audience == null && jwks == null) {
            System.out.println("WARNING: no JWT settings; accepting only the static development tokens.");
            return DomainEndpoint.developmentCallerResolver(federation);
        }
        if (issuer == null || audience == null || jwks == null)
            throw new IllegalArgumentException("--jwt-issuer, --jwt-audience and --jwks-uri must be given together");
        System.out.println("Validating RS256 JWTs from " + issuer + " for audience " + audience + ".");
        return new JwtCallerClaimsResolver(new JwtCallerClaimsResolver.Options(issuer, audience, jwks, null));
    }
    static void usage() {
        System.err.println("usage: conformance <definitions> [--summary file] | ask|ask-http <definitions> --caller <name> [--workflow name] [--as-of date] <intent> | api <definitions> --service <service-id> --port <port> [--plan file] | serve <definitions> --domain <name> [--port port] [--jwt-issuer iss --jwt-audience aud --jwks-uri url]");
    }
}
