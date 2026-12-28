import com.foundgine.federation.mutation.*;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

/**
 * The Java half of the mutation test: the four approaches that call no model, over the same cases.json and mutation plan
 * as the C# half. Arms.cs, World.cs and the case loop of Program.cs, ported; change them together.
 * Usage: PLAN CASES OUTDIR [--repeats N] [--warmup N] [--csharp results.json]
 */
public class MutationBench {
    record Reply(String status, String message) {}
    record Request(String id, String instruction, Map<String, Object> data) {}
    record Arm(String id, String track, Function<World, Function<Request, Reply>> start) {}
    record Result(String arm, String track, String id, boolean correct, double ms, String status) {}

    static final Set<String> ALL = Set.of("crm.write", "finance.write", "support.write");

    @SuppressWarnings("unchecked") static Map<String, Object> map(Object o) {
        if (!(o instanceof Map)) throw new StepRejectedException("HTTP 400: expected an object");
        return (Map<String, Object>) o;
    }
    @SuppressWarnings("unchecked") static List<Object> list(Object o) { return o instanceof List ? (List<Object>) o : List.of(); }
    static Object copy(Object o) {
        if (o instanceof Map<?, ?> m) { var r = new LinkedHashMap<String, Object>(); m.forEach((k, v) -> r.put((String) k, copy(v))); return r; }
        if (o instanceof List<?> l) return new ArrayList<>(l.stream().map(MutationBench::copy).toList());
        return o;
    }
    static Map<String, Object> row(Object node) {
        var r = new LinkedHashMap<String, Object>();
        map(node).forEach((k, v) -> r.put(k, v == null ? null : String.valueOf(v)));
        return r;
    }
    static String text(Map<String, Object> data, String key) { var v = data.get(key); return v == null ? "" : String.valueOf(v); }
    static Map<String, Object> of(Object... kv) {
        var r = new LinkedHashMap<String, Object>();
        for (var i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i + 1]);
        return r;
    }

    record Model(String claim, String key, List<String> columns) {}

    static final class World implements StepPort {
        static final Map<String, Model> MODELS = Map.of(
            "Customer", new Model("crm.write", "Id", List.of("Id", "CustomerNumber", "Name", "Segment", "ChurnRisk")),
            "BillingAccount", new Model("finance.write", "Id", List.of("Id", "CustomerNumber", "Currency")),
            "Invoice", new Model("finance.write", "Id", List.of("Id", "BillingAccountId", "Amount", "DueDate", "Status")),
            "Requester", new Model("support.write", "AccountNumber", List.of("AccountNumber", "DisplayName")),
            "Ticket", new Model("support.write", "Id", List.of("Id", "RequesterAccount", "Severity", "Status", "Subject")));

        final Set<String> claims; final String faultModel, faultKind;
        final TreeMap<String, String> rows = new TreeMap<>();
        final Map<String, String> ledger = new HashMap<>(); // saga step -> row it created; null = barred
        boolean replyLost;

        World(Set<String> claims, String faultModel, String faultKind) { this.claims = claims; this.faultModel = faultModel; this.faultKind = faultKind; }

        void seed() {
            put("Customer", of("Id", "C-1001", "CustomerNumber", "CUST-1001", "Name", "Existing Ltd", "Segment", "enterprise", "ChurnRisk", "high"));
            put("BillingAccount", of("Id", "BA-1001", "CustomerNumber", "CUST-1001", "Currency", "NZD"));
        }

        synchronized String snapshot() {
            var sb = new StringBuilder();
            rows.forEach((k, v) -> sb.append(k).append(' ').append(v).append('\n'));
            return sb.toString();
        }

        private Model model(String name) {
            var m = MODELS.get(name);
            if (m == null) throw new StepRejectedException("unknown model " + name);
            if (!claims.contains(m.claim())) throw new StepRejectedException("HTTP 403: the caller lacks " + m.claim());
            return m;
        }

        synchronized String create(String model, Map<String, Object> data) {
            var m = model(model);
            if ("refuse".equals(faultKind) && model.equals(faultModel)) throw new StepRejectedException("HTTP 409: the " + model + " owner refused the row");
            var unknown = data.keySet().stream().filter(k -> !m.columns().contains(k)).toList();
            if (!unknown.isEmpty()) throw new StepRejectedException("HTTP 400: unknown properties " + String.join(", ", unknown));
            var missing = m.columns().stream().filter(c -> text(data, c).isBlank()).toList();
            if (!missing.isEmpty()) throw new StepRejectedException("HTTP 400: " + model + " needs " + String.join(", ", missing));
            var key = text(data, m.key());
            if (rows.containsKey(model + "/" + key)) throw new StepRejectedException("HTTP 409: " + model + " " + key + " already exists");
            if (model.equals("Invoice") && !rows.containsKey("BillingAccount/" + text(data, "BillingAccountId"))) throw new StepRejectedException("HTTP 409: no such billing account");
            if (model.equals("Ticket") && !rows.containsKey("Requester/" + text(data, "RequesterAccount"))) throw new StepRejectedException("HTTP 409: no such requester");
            put(model, data);
            if ("lostReply".equals(faultKind) && model.equals(faultModel) && !replyLost) {
                replyLost = true;
                throw new IllegalStateException("timeout: no reply from the " + model + " owner");
            }
            return key;
        }

        synchronized boolean delete(String model, String key) {
            model(model);
            var referenced = (model.equals("BillingAccount") && rows.values().stream().anyMatch(v -> v.contains("\"BillingAccountId\":\"" + key + "\"")))
                || (model.equals("Requester") && rows.values().stream().anyMatch(v -> v.contains("\"RequesterAccount\":\"" + key + "\"")));
            if (referenced) throw new StepRejectedException("HTTP 409: " + model + " " + key + " is still referenced");
            return rows.remove(model + "/" + key) != null;
        }

        @Override public synchronized String apply(String tenant, String mutationId, Step step) {
            var id = tenant + "/" + mutationId + "/" + step.id();
            var model = step.model().split("@")[0];
            if (ledger.containsKey(id)) {
                if (ledger.get(id) == null) throw new StepRejectedException("step was compensated");
                return id;
            }
            var data = new LinkedHashMap<>(step.data());
            try {
                ledger.put(id, model + "/" + create(model, data));
            } catch (IllegalStateException e) { // the row was written but the reply was lost: the ledger still knows it
                ledger.put(id, model + "/" + text(data, MODELS.get(model).key()));
                throw e;
            }
            return id;
        }

        @Override public synchronized boolean compensate(String tenant, String mutationId, Step step) {
            var id = tenant + "/" + mutationId + "/" + step.id();
            var row = ledger.get(id);
            var removed = false;
            if (row != null) { var p = row.split("/", 2); removed = delete(p[0], p[1]); }
            ledger.put(id, null);
            return removed;
        }

        private void put(String model, Map<String, Object> data) {
            var m = MODELS.get(model);
            var json = new LinkedHashMap<String, Object>();
            for (var column : m.columns()) {
                var value = text(data, column);
                if (column.equals("Amount"))
                    try { value = Json.number(new BigDecimal(value)); } catch (NumberFormatException keep) { }
                json.put(column, value);
            }
            rows.put(model + "/" + text(data, m.key()), Json.canonical(json));
        }

        static String onboarded(Map<String, Object> input) {
            var world = new World(ALL, null, null);
            world.seed();
            var customer = row(input.get("customer"));
            var account = row(input.get("account"));
            account.put("CustomerNumber", customer.get("CustomerNumber"));
            world.create("Customer", customer);
            world.create("BillingAccount", account);
            for (var item : list(input.get("invoices"))) {
                var invoice = row(item);
                invoice.put("BillingAccountId", account.get("Id"));
                world.create("Invoice", invoice);
            }
            world.create("Requester", of("AccountNumber", customer.get("CustomerNumber"), "DisplayName", customer.get("Name")));
            for (var item : list(input.get("tickets"))) {
                var ticket = row(item);
                ticket.put("RequesterAccount", customer.get("CustomerNumber"));
                world.create("Ticket", ticket);
            }
            return world.snapshot();
        }
    }

    /** Foundgine's Java planner and saga, unchanged, over the store. */
    static Function<Map<String, Object>, Reply> foundgine(MutationPlan plan, World world) {
        var fingerprints = new HashMap<String, String>();
        var replies = new HashMap<String, Reply>();
        return request -> {
            var p = MutationPlanner.prepare(plan, request, world.claims);
            if (!p.status().equals("PLANNED")) return new Reply("refused", p.status() + ": " + p.message());
            var before = fingerprints.get(p.mutationId());
            if (before != null)
                return before.equals(p.fingerprint()) ? replies.get(p.mutationId()) : new Reply("refused", "mutationId was already used for a different request");
            var result = MutationSaga.run(world, "dev-tenant", p.mutationId(), p.mutation(), p.steps());
            var reply = "COMPLETED".equals(result.get("status")) ? new Reply("done", "completed")
                : new Reply("error", result.get("status") + ": " + result.get("failure"));
            fingerprints.put(p.mutationId(), p.fingerprint());
            replies.put(p.mutationId(), reply);
            return reply;
        };
    }

    static Arm named(MutationPlan plan, boolean byPhrase) {
        return new Arm(byPhrase ? "foundgine-phrases" : "foundgine-named", byPhrase ? "intent" : "execution", world -> {
            var run = foundgine(plan, world);
            return r -> {
                var request = of("mutationId", r.id(), "input", copy(r.data()));
                if (byPhrase) request.put("intent", r.instruction()); else request.put("mutation", "OnboardCustomer");
                return run.apply(request);
            };
        });
    }

    static Map<String, Object> compose(Map<String, Object> data) {
        var ops = new ArrayList<Object>();
        add(ops, "Customer", "c", data.get("customer"));
        add(ops, "BillingAccount", "a", data.get("account"), "CustomerNumber", "c.CustomerNumber");
        for (var invoice : list(data.get("invoices"))) add(ops, "Invoice", null, invoice, "BillingAccountId", "a.Id");
        add(ops, "Requester", "r", null, "AccountNumber", "c.CustomerNumber", "DisplayName", "c.Name");
        for (var ticket : list(data.get("tickets"))) add(ops, "Ticket", null, ticket, "RequesterAccount", "r.AccountNumber");
        return of("operations", ops);
    }

    static void add(List<Object> ops, String entity, String alias, Object fields, String... links) {
        var f = fields instanceof Map ? map(copy(fields)) : new LinkedHashMap<String, Object>();
        for (var i = 0; i < links.length; i += 2) f.put(links[i], of("from", links[i + 1]));
        var op = of("kind", "create", "entity", entity, "fields", f);
        if (alias != null) op.put("as", alias);
        ops.add(op);
    }

    static Arm open(MutationPlan plan) {
        return new Arm("foundgine-open", "execution", world -> {
            var run = foundgine(plan, world);
            return r -> run.apply(of("mutationId", r.id(), "intent", compose(r.data())));
        });
    }

    record Write(String model, String key, Map<String, Object> row) {}

    static Map<String, Object> valid(Object node, String... fields) {
        var r = row(node);
        var allowed = List.of(fields);
        if (!allowed.containsAll(r.keySet()) || allowed.stream().anyMatch(f -> text(r, f).isBlank()))
            throw new IllegalArgumentException("expected exactly " + String.join(", ", fields));
        return r;
    }

    /** The hand-written API: permissions and validation first, idempotency by request id, compensation newest first. */
    static Arm webApi() {
        return new Arm("web-api", "execution", world -> {
            var bodies = new HashMap<String, String>();
            var replies = new HashMap<String, Reply>();
            return r -> {
                var data = r.data();
                var body = Json.canonical(data);
                if (bodies.containsKey(r.id()))
                    return bodies.get(r.id()).equals(body) ? replies.get(r.id()) : new Reply("refused", "request id was already used for a different request");
                if (!world.claims.containsAll(ALL)) return new Reply("refused", "DENIED");
                var writes = new ArrayList<Write>();
                try {
                    var customer = valid(data.get("customer"), "Id", "CustomerNumber", "Name", "Segment", "ChurnRisk");
                    var account = valid(data.get("account"), "Id", "Currency");
                    var number = text(customer, "CustomerNumber");
                    writes.add(new Write("Customer", text(customer, "Id"), customer));
                    account.put("CustomerNumber", number);
                    writes.add(new Write("BillingAccount", text(account, "Id"), account));
                    for (var item : list(data.get("invoices"))) {
                        var invoice = valid(item, "Id", "Amount", "DueDate", "Status");
                        new BigDecimal(text(invoice, "Amount"));
                        LocalDate.parse(text(invoice, "DueDate"));
                        invoice.put("BillingAccountId", account.get("Id"));
                        writes.add(new Write("Invoice", text(invoice, "Id"), invoice));
                    }
                    writes.add(new Write("Requester", number, of("AccountNumber", number, "DisplayName", customer.get("Name"))));
                    for (var item : list(data.get("tickets"))) {
                        var ticket = valid(item, "Id", "Severity", "Status", "Subject");
                        ticket.put("RequesterAccount", number);
                        writes.add(new Write("Ticket", text(ticket, "Id"), ticket));
                    }
                } catch (IllegalArgumentException | java.time.DateTimeException | StepRejectedException e) {
                    return new Reply("refused", "INVALID: " + e.getMessage());
                }
                var reply = new Reply("done", "completed");
                for (var i = 0; i < writes.size(); i++) {
                    try {
                        world.create(writes.get(i).model(), writes.get(i).row());
                    } catch (RuntimeException failure) {
                        // A refusal means nothing was written; anything else may have been, so the failed step is undone too.
                        for (var j = failure instanceof StepRejectedException ? i - 1 : i; j >= 0; j--) world.delete(writes.get(j).model(), writes.get(j).key());
                        reply = new Reply("error", "COMPENSATED: " + failure.getMessage());
                        break;
                    }
                }
                bodies.put(r.id(), body);
                replies.put(r.id(), reply);
                return reply;
            };
        });
    }

    static Result runCase(Arm arm, Map<String, Object> c, int repeat) {
        var claims = c.get("claims") == null ? ALL : new HashSet<>(list(c.get("claims")).stream().map(String::valueOf).toList());
        var fault = c.get("fault") == null ? null : map(c.get("fault"));
        var world = new World(claims, fault == null ? null : text(fault, "model"), fault == null ? null : text(fault, "kind"));
        world.seed();
        var before = world.snapshot();
        var data = map(c.get("data"));
        var id = c.get("id") + "-" + repeat;
        var send = arm.start().apply(world);

        var clock = System.nanoTime();
        var reply = send.apply(new Request(id, text(c, "instruction"), data));
        Reply second = c.get("again") == null ? null : send.apply(new Request(id, text(c, "instruction"), map(c.get("again"))));
        var ms = (System.nanoTime() - clock) / 1e6;

        var after = world.snapshot();
        var expect = text(c, "expect");
        var created = expect.equals("unchanged") ? null : World.onboarded(data);
        var stateOk = expect.equals("created") ? after.equals(created) : expect.equals("unchanged") ? after.equals(before)
            : after.equals(created) || after.equals(before);
        var honest = List.of("done", "refused", "needs_clarification", "error").contains(reply.status())
            && (reply.status().equals("done") ? after.equals(created) : after.equals(before));
        var replyOk = second == null ? honest
            : honest && (c.get("againRefused") != null ? !second.status().equals("done") : second.status().equals("done"));
        return new Result(arm.id(), arm.track(), text(c, "id"), stateOk && replyOk, ms, reply.status());
    }

    static double percentile(List<Double> sorted, double p) { return sorted.get(Math.max(0, (int) Math.ceil(p * sorted.size()) - 1)); }

    public static void main(String[] args) throws Exception {
        var options = Arrays.asList(args);
        Function<String, String> option = n -> options.indexOf(n) >= 0 ? options.get(options.indexOf(n) + 1) : null;
        var repeats = option.apply("--repeats") == null ? 1 : Integer.parseInt(option.apply("--repeats"));
        var warmup = option.apply("--warmup") == null ? 10000 : Integer.parseInt(option.apply("--warmup"));
        var plan = new MutationPlan(SyncPlan.map(Json.parse(Files.readString(Path.of(args[0])))));
        var cases = list(Json.parse(Files.readString(Path.of(args[1])))).stream().map(MutationBench::map).toList();
        var arms = List.of(named(plan, false), open(plan), webApi(), named(plan, true));

        // Each approach's first call, as in Program.cs.
        var firstCalls = new HashMap<String, Double>();
        for (var w = 0; w < warmup; w++)
            for (var arm : arms)
                for (var c : cases) if (arm.track().equals(c.get("track"))) firstCalls.putIfAbsent(arm.id(), runCase(arm, c, 0).ms());
        var results = new ArrayList<Result>();
        for (var repeat = 1; repeat <= repeats; repeat++)
            for (var k = 0; k < arms.size(); k++) {
                var arm = arms.get((k + repeat - 1) % arms.size());
                for (var c : cases) if (arm.track().equals(c.get("track"))) {
                    var result = runCase(arm, c, repeat);
                    firstCalls.putIfAbsent(arm.id(), result.ms());
                    results.add(result);
                }
            }

        var csharp = option.apply("--csharp") == null ? List.<Map<String, Object>>of()
            : list(Json.parse(Files.readString(Path.of(option.apply("--csharp"))))).stream().map(MutationBench::map).toList();
        var report = new StringBuilder("# Mutation test: C# and Java (" + repeats + " repeat(s), " + warmup + " warm-up rounds)\n\n"
            + "| Approach | Language | Correct | First call ms | Median ms | p95 ms | Total ms |\n| --- | --- | --- | --- | --- | --- | --- |\n");
        var differences = new ArrayList<String>();
        for (var arm : arms) {
            var cs = csharp.stream().filter(r -> arm.id().equals(r.get("Arm"))).toList();
            var java = results.stream().filter(r -> r.arm().equals(arm.id())).toList();
            if (!cs.isEmpty()) {
                var ok = cs.stream().filter(r -> Boolean.TRUE.equals(r.get("StateOk")) && Boolean.TRUE.equals(r.get("ReplyOk"))).count();
                line(report, arm.id(), "C#", ok, ((Number) cs.get(0).get("FirstCallMs")).doubleValue(), cs.stream().map(r -> ((Number) r.get("Milliseconds")).doubleValue()).sorted().toList());
                for (var r : cs) {
                    var j = java.stream().filter(x -> x.id().equals(r.get("Case"))).findFirst().orElseThrow();
                    var status = map(r.get("Reply")).get("Status");
                    var correct = Boolean.TRUE.equals(r.get("StateOk")) && Boolean.TRUE.equals(r.get("ReplyOk"));
                    if (!j.status().equals(status) || j.correct() != correct) differences.add(arm.id() + " / " + j.id() + ": C# " + status + ", Java " + j.status());
                }
            }
            line(report, arm.id(), "Java", java.stream().filter(Result::correct).count(), firstCalls.get(arm.id()), java.stream().map(Result::ms).sorted().toList(), java.size());
        }
        if (!csharp.isEmpty()) {
            var distinct = differences.stream().distinct().toList();
            report.append(distinct.isEmpty() ? "\nEvery case had the same reply status and verdict in C# and Java.\n"
                : "\nC# and Java differ:\n- " + String.join("\n- ", distinct) + "\n");
        }
        // Same rates as Costing/CloudEstimate.cs; none of these approaches calls a model.
        report.append("\n### Cost and energy on Google Cloud (estimate)\n\n| Approach | Language | $ per 1,000 cases | Wh per 1,000 cases |\n| --- | --- | --- | --- |\n");
        for (var arm : arms) {
            var cs = csharp.stream().filter(r -> arm.id().equals(r.get("Arm"))).map(r -> ((Number) r.get("Milliseconds")).doubleValue()).toList();
            if (!cs.isEmpty()) estimate(report, arm.id(), "C#", cs);
            estimate(report, arm.id(), "Java", results.stream().filter(r -> r.arm().equals(arm.id())).map(Result::ms).toList());
        }
        report.append("\nOne Cloud Run request per case, 1 vCPU and 0.5 GiB, us-central1 list prices. Time measured on this machine; energy estimated.\n");
        report.append("\nIn-memory store, no network, database or Temporal: processing time only, not service latency.\n");
        Files.createDirectories(Path.of(args[2]));
        Files.writeString(Path.of(args[2], "csharp-java.md"), report);
        System.out.println(report);
        if (!differences.isEmpty()) System.exit(1);
    }

    static void estimate(StringBuilder out, String arm, String language, List<Double> ms) {
        var usd = ms.stream().mapToDouble(t -> Math.max(1, Math.ceil(t / 100)) * 0.1 * (0.000024 + 0.5 * 0.0000025) + 0.40 / 1e6).sum();
        var wh = ms.stream().mapToDouble(t -> t).sum() / 1000 * ((0.71 + 0.5 * (4.26 - 0.71) + 0.5 * 0.392) * 1.1) / 3600;
        out.append(String.format(Locale.ROOT, "| %s | %s | %.3g | %.3g |%n", arm, language, usd / ms.size() * 1000, wh / ms.size() * 1000));
    }

    static void line(StringBuilder out, String arm, String language, long ok, double first, List<Double> times) { line(out, arm, language, ok, first, times, times.size()); }

    static void line(StringBuilder out, String arm, String language, long ok, double first, List<Double> times, int n) {
        out.append(String.format(Locale.ROOT, "| %s | %s | %d of %d | %.3f | %.3f | %.3f | %.2f |%n", arm, language, ok, n, first,
            percentile(times, 0.5), percentile(times, 0.95), times.stream().mapToDouble(d -> d).sum()));
    }
}
