package com.enterprise.orchestration.plan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Deterministic PlanRuntime for conformance vectors. Activities and child workflows answer from scripts
 * ({"result": ...} or {"fail": {"type", "reason"}}); retries are the engine's job and are not simulated, so a scripted
 * failure is the final failure. Signals marked at "wait" arrive when the plan reaches a wait; an unsatisfied wait times out.
 */
final class SimulatedRuntime implements PlanRuntime {
    final List<Map<String, Object>> calls = new ArrayList<>();
    final List<String> waits = new ArrayList<>();
    private final Map<String, ArrayDeque<Map<String, Object>>> script = new HashMap<>();
    private final List<Runnable> atWait = new ArrayList<>();

    @SuppressWarnings("unchecked")
    SimulatedRuntime(Map<String, Object> activities) {
        for (var e : activities.entrySet()) {
            var q = new ArrayDeque<Map<String, Object>>();
            for (var r : (List<Object>) e.getValue()) q.add((Map<String, Object>) r);
            script.put(e.getKey(), q);
        }
    }

    void onWait(Runnable delivery) { atWait.add(delivery); }

    @Override
    public Object executeActivity(ActivityCall c) {
        var rec = new java.util.LinkedHashMap<String, Object>();
        rec.put("name", c.name());
        rec.put("taskQueue", c.taskQueue());
        rec.put("input", c.input());
        rec.put("detached", c.detached());
        rec.put("maximumAttempts", c.retry() == null ? null : (Object) java.math.BigDecimal.valueOf(c.retry().maximumAttempts()));
        rec.put("timeoutMs", java.math.BigDecimal.valueOf(c.timeoutMs()));
        calls.add(rec);
        return answer(c.name(), PlanFailure.Kind.ACTIVITY);
    }

    @Override
    public Object executeChild(ChildCall c) {
        var rec = new java.util.LinkedHashMap<String, Object>();
        rec.put("name", c.workflow());
        rec.put("taskQueue", c.taskQueue());
        rec.put("input", c.input());
        rec.put("workflowId", c.workflowId());
        rec.put("parentClosePolicy", c.parentClosePolicy());
        calls.add(rec);
        return answer(c.workflow(), PlanFailure.Kind.CHILD);
    }

    @SuppressWarnings("unchecked")
    private Object answer(String name, PlanFailure.Kind kind) {
        var q = script.get(name);
        if (q == null || q.isEmpty()) throw new PlanError("Conformance vector has no scripted answer for '" + name + "'");
        var a = q.size() > 1 ? q.poll() : q.peek(); // the last answer repeats
        if (a.containsKey("fail")) {
            var f = (Map<String, Object>) a.get("fail");
            throw new PlanFailure(kind, (String) f.get("type"), (String) f.get("reason"));
        }
        return a.get("result");
    }

    @Override
    public boolean await(long timeoutMs, BooleanSupplier condition) {
        for (var d : atWait) d.run();
        atWait.clear();
        var ok = condition.getAsBoolean();
        waits.add((ok ? "satisfied:" : "timeout:") + timeoutMs);
        return ok;
    }

    @Override
    public void parallel(List<Runnable> branches) { for (var b : branches) b.run(); }
}
