package com.enterprise.orchestration.plan;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes one workflow plan in IR form (generated/workflow-ir.v1.json; docs/workflow-execution-contract.md). One instance
 * per workflow execution: it holds the workflow's state, so signals and queries reach the object {@link #run} is executing.
 * The interpreter is pure and single-threaded: no I/O, no clock, no randomness. Every effect goes through the {@link PlanRuntime}.
 */
public final class PlanInterpreter {
    private static final class Returned {
        final Object value;
        Returned(Object value) { this.value = value; }
    }

    private final Map<String, Object> plan;
    private final PlanRuntime runtime;
    private final PlanHooks hooks;
    private final Map<String, Expr.Node> compiled = new HashMap<>();
    private final Map<String, Object> roots = new LinkedHashMap<>();
    private final Map<String, Object> steps = new LinkedHashMap<>();
    private final Map<String, Object> state = new LinkedHashMap<>();
    private final Map<String, Object> workflow = new LinkedHashMap<>();
    private final List<String> statuses;

    public PlanInterpreter(Map<String, Object> plan, PlanRuntime runtime, PlanHooks hooks) {
        this.plan = plan;
        this.runtime = runtime;
        this.hooks = hooks == null ? PlanHooks.NONE : hooks;
        this.statuses = strings(map(plan.get("status")).get("values"));
        state.putAll(map(plan.get("state")));
        roots.put("input", null);
        roots.put("steps", steps);
        roots.put("state", state);
        roots.put("failure", null);
        roots.put("args", null);
        roots.put("signal", null);
        roots.put("item", null);
        roots.put("workflow", workflow);
        workflow.put("status", map(plan.get("status")).get("initial"));
    }

    public String status() { return (String) workflow.get("status"); }

    /** Runs the plan to its {@code return}. Throws {@link PlanApplicationFailure} (a {@code fail} node), {@link PlanFailure} (uncaught activity/child failure) or {@link PlanError}. */
    public Object run(Object input) {
        roots.put("input", input);
        var r = execList(list(plan.get("steps")));
        if (r == null) throw new PlanError(plan.get("name") + ": the plan ended without a return");
        return r.value;
    }

    /** Delivers a signal. Runs its handler to completion before returning; a handler cannot suspend. */
    public void signal(String name, Object payload) {
        var s = map(plan.get("signals")).get(name);
        if (s == null) throw new PlanError(plan.get("name") + ": unknown signal '" + name + "'");
        var saved = roots.get("signal");
        roots.put("signal", payload);
        try {
            execList(list(map(s).get("handler")));
        } finally {
            roots.put("signal", saved);
        }
    }

    public Object query(String name) {
        var q = map(plan.get("queries")).get(name);
        if (q == null) throw new PlanError(plan.get("name") + ": unknown query '" + name + "'");
        return eval((String) map(q).get("source"));
    }

    // ---- execution ----

    private Returned execList(List<Object> nodes) {
        for (var n : nodes) {
            var r = exec(map(n));
            if (r != null) return r;
        }
        return null;
    }

    private Returned exec(Map<String, Object> n) {
        var when = (String) n.get("when");
        if (when != null && !Values.truthy(eval(when), "when"))  return null;
        var st = (String) n.get("status");
        if (st != null) setStatus(st);
        switch ((String) n.get("kind")) {
            case "activity": return activity(n);
            case "childWorkflow": return child(n);
            case "try": return tryNode(n);
            case "if": return Values.truthy(eval((String) n.get("cond")), "cond") ? execList(list(n.get("then"))) : execList(list(n.get("else")));
            case "wait": return wait(n);
            case "loop": return loop(n);
            case "parallel": return parallel(n);
            case "fanOut": return fanOut(n);
            case "set": for (var e : map(n.get("state")).entrySet()) state.put(e.getKey(), resolve(e.getValue())); return null;
            case "return": return new Returned(resolve(n.get("value")));
            case "fail": throw new PlanApplicationFailure((String) n.get("type"), String.valueOf(resolve(n.get("message"))), Boolean.TRUE.equals(n.get("nonRetryable")));
            case "call": store(n, hooks.call((String) n.get("hook"), resolve(n.get("args")))); return null;
            case "invoke": return invoke(n);
            default: throw new PlanError("Unknown node kind '" + n.get("kind") + "'");
        }
    }

    private Returned activity(Map<String, Object> n) {
        var call = new PlanRuntime.ActivityCall((String) n.get("activity"), (String) n.get("taskQueue"), resolve(n.get("input")),
                ((Number) n.get("timeoutMs")).longValue(), retry(n.get("retry")), Boolean.TRUE.equals(n.get("detached")));
        try {
            store(n, runtime.executeActivity(call));
        } catch (PlanFailure f) {
            if (!Boolean.TRUE.equals(n.get("bestEffort"))) throw f;
        }
        return null;
    }

    private Returned child(Map<String, Object> n) {
        var timeout = n.get("timeoutMs");
        var id = n.get("workflowId") == null ? null : String.valueOf(resolve(n.get("workflowId")));
        store(n, runtime.executeChild(new PlanRuntime.ChildCall((String) n.get("workflow"), (String) n.get("taskQueue"), id, resolve(n.get("input")),
                (String) n.get("parentClosePolicy"), (String) n.get("idReusePolicy"), timeout == null ? null : ((Number) timeout).longValue())));
        return null;
    }

    private Returned tryNode(Map<String, Object> n) {
        try {
            return execList(list(n.get("body")));
        } catch (PlanFailure f) {
            var saved = roots.get("failure");
            var failure = new LinkedHashMap<String, Object>();
            failure.put("reason", f.reason());
            failure.put("type", f.type());
            roots.put("failure", failure);
            try {
                return execList(list(n.get("catch")));
            } finally {
                roots.put("failure", saved);
            }
        }
    }

    private Returned wait(Map<String, Object> n) {
        var cond = (String) n.get("condition");
        var timeout = n.get("timeoutMs"); // null: no timeout, passed to the runtime as -1
        var ok = runtime.await(timeout == null ? -1L : ((Number) timeout).longValue(), () -> Values.truthy(eval(cond), "condition"));
        if (!ok && timeout == null) throw new PlanError("a wait without a timeout returned false");
        if (n.get("into") != null) steps.put((String) n.get("into"), ok);
        return ok ? null : execList(list(n.get("onTimeout")));
    }

    private Returned loop(Map<String, Object> n) {
        var max = eval((String) n.get("maxIterations"));
        if (!(max instanceof Number m)) throw new PlanError("loop maxIterations must be a number but found " + Values.describe(max));
        long limit = Values.toDecimal(m).longValue();
        var counter = (String) n.get("counter");
        for (long i = 1; i <= limit; i++) {
            state.put(counter, BigDecimal.valueOf(i));
            var r = execList(list(n.get("body")));
            if (r != null) return r;
        }
        return execList(list(n.get("onExhausted")));
    }

    private Returned parallel(Map<String, Object> n) {
        var branches = new ArrayList<Runnable>();
        for (var b : list(n.get("branches"))) branches.add(() -> execList(list(b)));
        runtime.parallel(branches);
        return null;
    }

    /**
     * One activity per item of a list, all in flight together. Every call (task queue, input) is resolved here, on the
     * plan's thread and before any branch runs, so the {@code item} root is never read while another branch could change it.
     * The answers are stored under {@code into} as a list in item order. An empty list makes no call. A failure is the
     * runtime's first failure, as for {@code parallel}.
     */
    private Returned fanOut(Map<String, Object> n) {
        var items = eval((String) n.get("items"));
        if (items == null) items = List.of();
        if (!(items instanceof List<?> list)) throw new PlanError("fanOut items must be a list but found " + Values.describe(items));
        var retry = retry(n.get("retry"));
        var timeoutMs = ((Number) n.get("timeoutMs")).longValue();
        var calls = new ArrayList<PlanRuntime.ActivityCall>();
        var saved = roots.get("item");
        try {
            for (var item : list) {
                roots.put("item", item);
                var queue = resolve(n.get("taskQueue"));
                if (!(queue instanceof String q) || q.isEmpty()) throw new PlanError("fanOut taskQueue must be a non-empty string but found " + Values.describe(queue));
                calls.add(new PlanRuntime.ActivityCall((String) n.get("activity"), q, resolve(n.get("input")), timeoutMs, retry, false));
            }
        } finally {
            roots.put("item", saved);
        }
        var answers = new Object[calls.size()];
        var branches = new ArrayList<Runnable>();
        for (int i = 0; i < calls.size(); i++) {
            final int at = i;
            branches.add(() -> answers[at] = runtime.executeActivity(calls.get(at)));
        }
        if (!branches.isEmpty()) runtime.parallel(branches);
        store(n, new ArrayList<Object>(java.util.Arrays.asList(answers)));
        return null;
    }

    private Returned invoke(Map<String, Object> n) {
        var p = map(map(plan.get("procedures")).get(n.get("procedure")));
        var args = map(resolve(n.get("args")));
        var saved = roots.get("args");
        roots.put("args", args);
        try {
            return execList(list(p.get("steps")));
        } finally {
            roots.put("args", saved);
        }
    }

    // ---- helpers ----

    private void setStatus(String s) {
        if (!statuses.contains(s)) throw new PlanError(plan.get("name") + ": status '" + s + "' is not declared");
        workflow.put("status", s);
    }

    private void store(Map<String, Object> n, Object value) {
        if (n.get("into") != null) steps.put((String) n.get("into"), value);
    }

    private Object eval(String expression) {
        return compiled.computeIfAbsent(expression, Expr::parse).eval(roots);
    }

    /** A whole-string ${...} is an expression (the IR stores it as {"$expr": "..."}); everything else is a literal. */
    @SuppressWarnings("unchecked")
    private Object resolve(Object t) {
        if (t instanceof Map<?, ?> m) {
            if (m.size() == 1 && m.containsKey("$expr")) return eval((String) m.get("$expr"));
            var out = new LinkedHashMap<String, Object>();
            for (var e : ((Map<String, Object>) m).entrySet()) out.put(e.getKey(), resolve(e.getValue()));
            return out;
        }
        if (t instanceof List<?> l) {
            var out = new ArrayList<Object>();
            for (var x : l) out.add(resolve(x));
            return out;
        }
        return t;
    }

    private static PlanRuntime.RetryPolicy retry(Object r) {
        if (r == null) return null;
        var m = map(r);
        return new PlanRuntime.RetryPolicy(num(m.get("initialIntervalMs")), m.get("backoffCoefficient") == null ? null : ((Number) m.get("backoffCoefficient")).doubleValue(),
                num(m.get("maximumIntervalMs")), ((Number) m.get("maximumAttempts")).intValue(), strings(m.get("doNotRetry")));
    }

    private static Long num(Object o) { return o == null ? null : ((Number) o).longValue(); }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        if (o == null) return Map.of();
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new PlanError("IR: expected an object but found " + Values.describe(o));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        if (o == null) return List.of();
        if (o instanceof List<?> l) return (List<Object>) l;
        throw new PlanError("IR: expected an array but found " + Values.describe(o));
    }

    private static List<String> strings(Object o) {
        var out = new ArrayList<String>();
        for (var x : list(o)) out.add((String) x);
        return out;
    }
}
