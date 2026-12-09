package com.enterprise.orchestration.plan;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Runs the shared conformance vectors (contracts/workflow-conformance/*.json) against the Java interpreter. The same vectors
 * run against the C# interpreter; both must produce identical results. Usable without Maven:
 * {@code java PlanConformance <ir.json> <vector dir>}.
 */
public final class PlanConformance {
    private PlanConformance() {}

    @SuppressWarnings("unchecked")
    public static List<String> run(Path irFile, Path vectorDir) throws Exception {
        var ir = Json.parseObject(Files.readString(irFile));
        var plans = new java.util.HashMap<String, Map<String, Object>>();
        for (var w : (List<Object>) ir.get("workflows")) plans.put((String) ((Map<String, Object>) w).get("name"), (Map<String, Object>) w);
        var failures = new ArrayList<String>();
        int count = 0;
        try (Stream<Path> files = Files.list(vectorDir)) {
            for (var f : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                for (var c : (List<Object>) Json.parseObject(Files.readString(f)).get("cases")) {
                    var vec = (Map<String, Object>) c;
                    count++;
                    try {
                        var plan = vec.get("plan") instanceof String name ? plans.get(name) : (Map<String, Object>) vec.get("planInline");
                        if (plan == null) throw new PlanError("unknown plan " + vec.get("plan"));
                        check(plan, vec);
                    } catch (AssertionError | RuntimeException e) {
                        failures.add(f.getFileName() + " :: " + vec.get("name") + " :: " + e.getMessage());
                    }
                }
            }
        }
        System.out.println("conformance: " + count + " vectors, " + failures.size() + " failed");
        return failures;
    }

    @SuppressWarnings("unchecked")
    private static void check(Map<String, Object> plan, Map<String, Object> vec) {
        var rt = new SimulatedRuntime((Map<String, Object>) vec.getOrDefault("activities", Map.of()));
        PlanHooks hooks = PlanHooks.NONE;
        if (vec.get("hooks") instanceof Map<?, ?> h) {
            // {"returns": v} answers every call with v; {"sequence": [a, b, ...]} answers call n with item n (the last repeats).
            var calls = new java.util.HashMap<String, Integer>();
            hooks = (name, args) -> {
                var spec = (Map<String, Object>) h.get(name);
                if (spec == null) throw new PlanError("no hook " + name);
                if (!spec.containsKey("sequence")) return spec.get("returns");
                var seq = (List<Object>) spec.get("sequence");
                int n = calls.merge(name, 1, Integer::sum) - 1;
                return seq.get(Math.min(n, seq.size() - 1));
            };
        }
        var interp = new PlanInterpreter(plan, rt, hooks);
        var expect = (Map<String, Object>) vec.get("expect");
        for (var e : (List<Object>) vec.getOrDefault("signals", List.of())) {
            var s = (Map<String, Object>) e;
            Runnable deliver = () -> interp.signal((String) s.get("name"), s.get("payload"));
            if ("wait".equals(s.get("at"))) rt.onWait(deliver); else deliver.run();
        }
        Object result = null;
        Map<String, Object> failure = null;
        try {
            result = interp.run(vec.get("input"));
        } catch (PlanApplicationFailure f) {
            failure = Map.of("kind", "application", "type", f.type(), "message", f.getMessage());
        } catch (PlanFailure f) {
            failure = Map.of("kind", "failure", "type", f.type(), "message", f.reason());
        } catch (PlanError f) {
            failure = Map.of("kind", "planError", "type", "", "message", f.getMessage());
        }
        if (expect.containsKey("failure")) {
            var want = (Map<String, Object>) expect.get("failure");
            if (failure == null) throw new AssertionError("expected failure " + Json.write(want) + " but the plan returned " + Json.write(result));
            for (var e : want.entrySet()) {
                var got = failure.get(e.getKey());
                if ("messageContains".equals(e.getKey())) {
                    if (!String.valueOf(failure.get("message")).contains((String) e.getValue())) throw new AssertionError("failure message '" + failure.get("message") + "' lacks '" + e.getValue() + "'");
                } else if (!Values.valueEquals(got, e.getValue())) throw new AssertionError("failure." + e.getKey() + " expected " + e.getValue() + " but was " + got);
            }
        } else {
            if (failure != null) throw new AssertionError("unexpected failure " + Json.write(failure));
            if (!Values.valueEquals(result, expect.get("result"))) throw new AssertionError("result expected " + Json.write(expect.get("result")) + " but was " + Json.write(result));
        }
        if (expect.containsKey("calls")) {
            var want = (List<Object>) expect.get("calls");
            if (want.size() != rt.calls.size()) throw new AssertionError("expected " + want.size() + " calls " + names(want) + " but made " + rt.calls.size() + " " + names(new ArrayList<Object>(rt.calls)));
            for (int i = 0; i < want.size(); i++)
                for (var e : ((Map<String, Object>) want.get(i)).entrySet())
                    if (!Values.valueEquals(rt.calls.get(i).get(e.getKey()), e.getValue()))
                        throw new AssertionError("call " + i + " (" + rt.calls.get(i).get("name") + ") " + e.getKey() + " expected " + Json.write(e.getValue()) + " but was " + Json.write(rt.calls.get(i).get(e.getKey())));
        }
        if (expect.containsKey("waits") && !Values.valueEquals(rt.waits.stream().map(x -> (Object) x).toList(), expect.get("waits")))
            throw new AssertionError("waits expected " + Json.write(expect.get("waits")) + " but were " + Json.write(rt.waits));
        if (expect.containsKey("status") && !expect.get("status").equals(interp.status()))
            throw new AssertionError("final status expected " + expect.get("status") + " but was " + interp.status());
        if (expect.containsKey("queries"))
            for (var e : ((Map<String, Object>) expect.get("queries")).entrySet())
                if (!Values.valueEquals(interp.query(e.getKey()), e.getValue())) throw new AssertionError("query " + e.getKey() + " expected " + Json.write(e.getValue()) + " but was " + Json.write(interp.query(e.getKey())));
    }

    @SuppressWarnings("unchecked")
    private static String names(List<Object> calls) {
        var out = new ArrayList<String>();
        for (var c : calls) out.add((String) ((Map<String, Object>) c).get("name"));
        return out.toString();
    }

    public static void main(String[] args) throws Exception {
        var failures = run(Path.of(args[0]), Path.of(args[1]));
        failures.forEach(f -> System.err.println("FAIL " + f));
        System.exit(failures.isEmpty() ? 0 : 1);
    }
}
