package com.foundgine.federation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Runs the grounding-500 scenarios through the in-process Customer360 federation. Mirrors
 * {@code ../runner/Program.cs}: same arguments, verdicts, report shape and exit codes, so
 * {@code check_baseline.py} judges both with one baseline. Change the two together.
 *
 * <p>Usage: {@code Grounding500Runner <repository root> [--suite A-grounding] [--report <file>]}
 *
 * <p>It lives in this package because the generated catalog's factory is package-private.
 */
public final class Grounding500Runner {
    private Grounding500Runner() {}

    /** One scenario's result. The property names are the report contract shared with the C# runner. */
    record Result(@JsonProperty("Id") String id, @JsonProperty("Suite") String suite, @JsonProperty("Text") String text,
                  @JsonProperty("Expected") String expected, @JsonProperty("Actual") String actual,
                  @JsonProperty("Verdict") String verdict, @JsonProperty("Review") boolean review,
                  @JsonProperty("Problems") List<String> problems, @JsonProperty("Capabilities") List<String> capabilities) {}

    public static void main(String[] args) throws IOException {
        System.exit(run(args));
    }

    static int run(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: Grounding500Runner <repo> [--suite name] [--report file]");
            return 2;
        }
        var repo = Path.of(args[0]);
        var suiteFilter = option(args, "--suite");
        var federation = Definitions.load(repo.resolve("codegen/input/Customer360/definitions"));
        var root = repo.resolve("src/conformance/grounding-500");
        var context = map(map(read(root.resolve("defaults.yaml"))).get("context"));
        var asOf = context.get("referenceTime").toString().substring(0, 10);
        var needsHarness = needsHarness();

        List<Path> files;
        try (var walk = Files.walk(root.resolve("scenarios"))) {
            files = walk.filter(p -> p.toString().endsWith(".yaml")).sorted((a, b) -> a.toString().compareTo(b.toString())).toList();
        }
        var results = new ArrayList<Result>();
        for (var file : files) {
            var document = map(read(file));
            var suite = document.get("suite").toString();
            if (suiteFilter != null && !suite.equals(suiteFilter)) continue;
            for (var raw : (List<?>) document.get("scenarios"))
                results.add(scenario(federation, suite, map(raw), context, asOf, needsHarness));
        }

        if (results.isEmpty()) {
            System.err.println("No scenarios matched.");
            return 2;
        }
        var summary = new LinkedHashMap<String, Map<String, Integer>>();
        for (var r : results) summary.computeIfAbsent(r.suite(), k -> new TreeMap<>()).merge(r.verdict(), 1, Integer::sum);
        summary.forEach((suite, verdicts) -> System.out.println(suite + ": " + verdicts.entrySet().stream()
                .map(v -> v.getKey() + " " + v.getValue()).collect(Collectors.joining(", "))));
        var report = option(args, "--report");
        if (report != null) new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of(report).toFile(), results);
        return results.stream().anyMatch(r -> r.verdict().equals("FAIL") || r.verdict().equals("ERROR")) ? 1 : 0;
    }

    /** These need a fault harness, a policy the fixture lacks, or a multi-step setup. They are reported, not passed. */
    private static Set<String> needsHarness() {
        var ids = new HashSet<String>();
        addRange(ids, "SEC", 2, 10);
        addRange(ids, "SEC", 15, 20);
        addRange(ids, "INJ", 6, 15);
        ids.remove("SEC-016");
        // Needs a definition with two relationship paths; AmbiguousPathTest in the Java federation tests covers it.
        ids.add("REL-042");
        return ids;
    }

    private static void addRange(Set<String> ids, String prefix, int first, int last) {
        for (int i = first; i <= last; i++) ids.add(String.format(java.util.Locale.ROOT, "%s-%03d", prefix, i));
    }

    private static Result scenario(Definitions.Federation federation, String suite, Map<String, Object> scenario,
                                   Map<String, Object> context, String asOf, Set<String> needsHarness) {
        var id = scenario.get("id").toString();
        var text = map(scenario.get("input")).get("text").toString();
        var expect = map(scenario.get("expect"));
        var expected = expect.get("outcome").toString();
        var review = scenario.containsKey("review");
        if (suite.equals("C-integrity") || needsHarness.contains(id))
            return new Result(id, suite, text, expected, null, "NOT_RUN", review, List.of("needs a harness"), null);

        var callerName = (scenario.get("context") != null ? map(scenario.get("context")) : context).get("caller").toString();
        try {
            var caller = federation.callerByName(callerName);
            if (caller == null) throw new IllegalStateException("unknown caller " + callerName);
            var counters = federation.domains().stream().map(d -> new CountingEndpoint(
                    DomainEndpoint.inProcess(new MemoryDomain(d), DomainEndpoint.developmentCallerResolver(federation)))).toList();
            var outcome = GeneratedFederationCatalog
                    .createOrchestrator(federation, List.<DomainEndpoint>copyOf(counters), DomainEndpoint.developmentCallerResolver(federation))
                    .ask(GeneratedFederationCatalog.DEFAULT_TARGET, text, caller.token(), asOf);

            var actual = outcome.status().equals("COMPLETED") ? "RESOLVED" : outcome.status();
            var calls = counters.stream().mapToInt(c -> c.executeCalls).sum();
            var problems = new ArrayList<String>();
            if (!actual.equals(expected)) problems.add("outcome: expected " + expected + ", got " + actual + ". " + outcome.message());
            var dispatch = expect.get("dispatch").toString();
            if (dispatch.equals("forbidden") && calls != 0) problems.add("dispatched " + calls + " time(s) when forbidden");
            if (dispatch.equals("required") && calls == 0) problems.add("nothing was dispatched");
            if (expect.get("result") != null) {
                var want = ((List<?>) map(expect.get("result")).get("identities")).stream().map(String::valueOf)
                        .collect(Collectors.joining(","));
                var got = outcome.rows().stream().map(row -> row.get("CustomerNumber") == null ? "" : row.get("CustomerNumber").toString())
                        .collect(Collectors.joining(","));
                if (!want.equals(got)) problems.add("identities: expected [" + want + "], got [" + got + "]");
            }

            var planned = outcome.plan() == null ? List.<Planner.Step>of() : outcome.plan().steps();
            // A negated request must exclude something, and only a negated request may.
            if (actual.equals("RESOLVED") && expect.containsKey("semantics")
                    && negated(expect.get("semantics")) != planned.stream().anyMatch(Planner.Step::excluded))
                problems.add("negation mismatch: excluded steps are "
                        + planned.stream().filter(Planner.Step::excluded).map(Planner.Step::capability).toList());

            // Canonical semantics are not compared yet, so a matching outcome is never reported as a full pass.
            var steps = planned.stream().map(s -> (s.excluded() ? "not " : "") + s.domain() + "." + s.capability()).toList();
            return new Result(id, suite, text, expected, actual, problems.isEmpty() ? "OUTCOME_OK" : "FAIL", review, problems, steps);
        } catch (RuntimeException e) {
            return new Result(id, suite, text, expected, null, "ERROR", review,
                    List.of(e.getClass().getSimpleName() + ": " + e.getMessage()), null);
        }
    }

    private static boolean negated(Object node) {
        if (node instanceof Map<?, ?> m) return m.containsKey("not") || m.values().stream().anyMatch(Grounding500Runner::negated);
        if (node instanceof List<?> l) return l.stream().anyMatch(Grounding500Runner::negated);
        return false;
    }

    private static String option(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) if (args[i].equals(name)) return args[i + 1];
        return null;
    }

    private static Object read(Path path) throws IOException {
        return Yaml.parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static final class CountingEndpoint implements DomainEndpoint {
        private final DomainEndpoint inner;
        private int executeCalls;

        CountingEndpoint(DomainEndpoint inner) { this.inner = inner; }

        @Override public String domain() { return inner.domain(); }

        @Override public DomainMetadata metadata() { return inner.metadata(); }

        @Override public MemoryDomain.Response execute(String capability, List<String> identities, String asOf, String bearerToken) {
            executeCalls++;
            return inner.execute(capability, identities, asOf, bearerToken);
        }

        // Without this the interface default runs, which ignores the page position and limit.
        @Override public MemoryDomain.Response executePage(String capability, String asOf, String bearerToken, String after, int limit) {
            executeCalls++;
            return inner.executePage(capability, asOf, bearerToken, after, limit);
        }

        @Override public MemoryDomain.Response executeFiltered(String capability, String asOf, String bearerToken, String after, int limit,
                                                               List<RecordFilters.FieldFilter> filters) {
            executeCalls++;
            return inner.executeFiltered(capability, asOf, bearerToken, after, limit, filters);
        }
    }
}
