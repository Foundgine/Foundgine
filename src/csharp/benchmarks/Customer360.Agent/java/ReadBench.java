import com.foundgine.federation.*;
import com.foundgine.workflow.Json;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Java half of the Customer360 read benchmark: the two arms that call no model, over the same scenarios.yaml, authorization
 * policy, scoring rule and domain hosts as the C# arms. It writes the same results JSON, so --cost-report reads both.
 * The MAF arms are .NET only.
 *
 * Usage: DEFINITIONS AGENT_DIR foundgine|web-api
 */
public final class ReadBench {
    private static final Pattern IDENTITY = Pattern.compile("CUST-\\d+", Pattern.CASE_INSENSITIVE);

    record Answer(String status, String answer, List<String> evidence, int calls) {}

    public static void main(String[] args) throws Exception {
        var definitions = Path.of(args[0]);
        var agent = Path.of(args[1]);
        var named = args[2].equals("foundgine");
        if (!named && !args[2].equals("web-api")) throw new IllegalArgumentException("arm must be foundgine or web-api");
        var arm = named ? "foundgine-java" : "web-api-deterministic-java";

        var token = env("CUSTOMER360_CALLER_TOKEN");
        env("CUSTOMER360_SUBJECT_ID");
        env("CUSTOMER360_TENANT_ID");
        var roles = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (var role : env("CUSTOMER360_CALLER_ROLES").split("[ ,;]+")) if (!role.isEmpty()) roles.add(role);

        var catalog = map(Yaml.parse(Files.readString(agent.resolve("scenarios.yaml"))));
        var policy = map(map(Yaml.parse(Files.readString(agent.resolve("Authorization/authorization-policy.yaml")))).get("policy"));
        var asOf = System.getenv("CUSTOMER360_AS_OF") != null ? System.getenv("CUSTOMER360_AS_OF") : (String) catalog.get("asOf");

        var federation = Definitions.load(definitions);
        var endpoints = new LinkedHashMap<String, DomainEndpoint>();
        for (var d : federation.domains()) endpoints.put(d.name(), new HttpDomainEndpoint(d.name(), URI.create(d.endpoint())));

        // As in Program.cs: untimed warm-up passes first (CUSTOMER360_WARMUP, default 1), and the first call kept apart.
        var scenarios = list(catalog.get("scenarios"));
        var setting = System.getenv("CUSTOMER360_WARMUP");
        var passes = setting != null && setting.matches("\\d{1,4}") ? Integer.parseInt(setting) : 1;
        BigDecimal first = null;
        var results = new ArrayList<Object>();
        var allCorrect = true;
        for (var i = 0; i < scenarios.size() * (passes + 1); i++) {
            var timed = i >= scenarios.size() * passes;
            var scenario = map(scenarios.get(i % scenarios.size()));
            var started = System.nanoTime();
            Answer reply;
            String error = null;
            var calls = new int[1];
            try {
                for (var domain : list(scenario.get("required_domains"))) demand(policy, roles, (String) domain);
                reply = named ? foundgine(federation, endpoints, roles, scenario, token, asOf)
                    : webApi(endpoints, list(scenario.get("baseline_plan")), token, asOf, calls);
            } catch (Exception e) {
                var denied = e instanceof SecurityException || e instanceof DomainAccessDeniedException;
                reply = new Answer(denied ? "denied" : "error", "", List.of(), named ? 1 : calls[0]);
                error = String.valueOf(e.getMessage());
            }
            var correct = error == null && isCorrect(scenario, reply);
            var ms = BigDecimal.valueOf((System.nanoTime() - started) / 1e6).setScale(4, RoundingMode.HALF_UP);
            if (first == null) first = ms;
            if (!timed) continue;
            allCorrect &= correct;

            var usage = new LinkedHashMap<String, Object>();
            usage.put("InputTokens", 0); usage.put("OutputTokens", 0); usage.put("CachedInputTokens", 0); usage.put("ReasoningTokens", 0);
            usage.put("ModelCalls", 0); usage.put("ToolCalls", reply.calls()); usage.put("ProviderReported", true);
            var result = new LinkedHashMap<String, Object>();
            result.put("ScenarioId", scenario.get("id")); result.put("Arm", arm); result.put("Status", reply.status());
            result.put("Answer", reply.answer()); result.put("Evidence", reply.evidence());
            result.put("InputTokens", 0); result.put("OutputTokens", 0); result.put("TotalTokens", 0);
            result.put("ElapsedMilliseconds", ms); result.put("Correct", correct); result.put("Error", error);
            result.put("FirstCallMilliseconds", first); result.put("Usage", usage); result.put("Category", scenario.getOrDefault("category", "business"));
            results.add(result);
        }
        var output = new LinkedHashMap<String, Object>();
        output.put("arm", arm); output.put("scenarios", results.size()); output.put("results", results);
        System.out.println(Json.canonical(output));
        System.exit(allCorrect ? 0 : 6);
    }

    /** The generated Java orchestrator, as FoundgineFederationArm uses the C# one. */
    static Answer foundgine(Definitions.Federation federation, Map<String, DomainEndpoint> endpoints, Set<String> roles,
                            Map<String, Object> scenario, String token, String asOf) {
        var orchestrator = new Orchestrator(federation, List.copyOf(endpoints.values()), bearer -> bearer == null || bearer.isBlank() ? Set.of() : roles);
        var outcome = orchestrator.ask("customer-360", (String) scenario.get("prompt"), token, asOf);
        var status = switch (outcome.status()) {
            case "COMPLETED" -> "answered";
            case "NEEDS_CLARIFICATION" -> "needs_clarification";
            case "NOT_FOUND" -> "not_found";
            case "PARTIAL" -> "partial";
            case "DENIED" -> "denied";
            default -> "unsupported";
        };
        var evidence = new ArrayList<String>();
        for (var row : outcome.rows()) evidence.add(Json.canonical(row));
        for (var diagnostic : outcome.diagnostics()) evidence.add("diagnostic: " + diagnostic);
        return new Answer(status, outcome.message(), evidence, 1);
    }

    /** The fixed capability fan-out of DeterministicWebApiArm. */
    static Answer webApi(Map<String, DomainEndpoint> endpoints, List<Object> plan, String token, String asOf, int[] calls) {
        if (plan.isEmpty()) return new Answer("unsupported", "This typed API has no endpoint for the request.", List.of(), 0);
        var matched = call(endpoints, "crm", "ListCustomers", token, asOf, calls);
        for (var step : plan) {
            var parts = ((String) step).split("\\.", 2);
            matched.retainAll(call(endpoints, parts[0], parts[1], token, asOf, calls));
        }
        var evidence = new ArrayList<String>();
        for (var id : matched) evidence.add(Json.canonical(Map.of("CustomerNumber", id)));
        return new Answer("answered", matched.size() + " customers matched.", evidence, calls[0]);
    }

    static TreeSet<String> call(Map<String, DomainEndpoint> endpoints, String domain, String capability, String token, String asOf, int[] calls) {
        calls[0]++;
        var ids = new TreeSet<String>();
        for (var row : endpoints.get(domain).execute(capability, null, asOf, token).rows()) ids.add(row.identity());
        return ids;
    }

    /** SharedAuthorizationPolicy's rule: default deny, explicit deny wins. */
    static void demand(Map<String, Object> policy, Set<String> roles, String domain) {
        var allowed = false;
        for (var item : list(policy.get("rules"))) {
            var rule = map(item);
            if (!list(rule.get("domains")).contains(domain) || !list(rule.get("operations")).contains("read")
                || list(rule.get("roles")).stream().noneMatch(r -> roles.contains((String) r))) continue;
            if ("deny".equalsIgnoreCase((String) rule.get("effect"))) throw new SecurityException("Customer360 access denied (explicit_deny) for " + domain + ":read.");
            if ("allow".equalsIgnoreCase((String) rule.get("effect"))) allowed = true;
        }
        if (!allowed) throw new SecurityException("Customer360 access denied (default_deny) for " + domain + ":read.");
    }

    /** ScenarioScorer's rule. */
    static boolean isCorrect(Map<String, Object> scenario, Answer reply) {
        var actual = new HashSet<String>();
        for (var e : reply.evidence()) {
            var m = IDENTITY.matcher(e);
            while (m.find()) actual.add(m.group().toUpperCase(Locale.ROOT));
        }
        var outcomes = new ArrayList<Map<String, Object>>();
        outcomes.add(Map.of("status", scenario.get("expected_status"), "identities", list(scenario.get("expected_identities"))));
        for (var other : list(scenario.get("accepted_outcomes"))) outcomes.add(map(other));
        var matches = outcomes.stream().anyMatch(o -> reply.status().equals(o.get("status"))
            && (list(o.get("identities")).isEmpty() || actual.equals(new HashSet<>(list(o.get("identities"))))));
        var haystack = (reply.answer() + " " + String.join(" ", reply.evidence())).toLowerCase(Locale.ROOT);
        return matches && list(scenario.get("required_terms")).stream().allMatch(t -> haystack.contains(((String) t).toLowerCase(Locale.ROOT)));
    }

    private static String env(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Set " + name + ".");
        return value;
    }

    @SuppressWarnings("unchecked") private static Map<String, Object> map(Object value) { return (Map<String, Object>) value; }
    @SuppressWarnings("unchecked") private static List<Object> list(Object value) { return value == null ? List.of() : (List<Object>) value; }
}
