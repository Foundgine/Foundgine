package com.enterprise.orchestration.fulfilment;

import com.enterprise.orchestration.plan.PlanError;
import com.enterprise.orchestration.plan.PlanHooks;
import com.foundgine.workflow.StitchSession;
import com.foundgine.workflow.StitchSession.DomainRead;
import com.foundgine.workflow.StitchSession.DomainReadResponse;
import com.foundgine.workflow.StitchingException;
import com.foundgine.workflow.WorkflowModel;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binds the {@code stitch.*} hooks of the CustomerFulfilmentWorkflow plan (crm/definition/workflows/customer-fulfilment.yaml)
 * to the foundgine-workflow {@link StitchSession}. Plan values are JSON (maps, lists, decimals); this class only converts them
 * to and from the session's types, so planning and joining stay in the library.
 *
 * <p>One instance serves one workflow execution: it holds the session. That is deterministic because the session is pure and
 * replay makes the same calls in the same order with the same recorded answers, rebuilding the same session. Never share an
 * instance across executions. A rejected answer or an invalid plan is returned as its message (blank means fine) so the plan
 * decides how the workflow fails; a call out of order is a bug in the plan and throws {@link PlanError}.
 */
public final class StitchHooks implements PlanHooks {
    private final WorkflowModel model;
    private StitchSession session;
    private List<DomainRead> wave = List.of();

    /** The model is built from the vocabularies packaged with the worker, so replay sees what the first execution saw. */
    public StitchHooks() { this(Models.MODEL); }

    public StitchHooks(WorkflowModel model) { this.model = model; }

    private static final class Models {
        static final WorkflowModel MODEL = OrderToCashWorkflowModel.create();
    }

    @Override
    public Object call(String hook, Object args) {
        return switch (hook) {
            case "stitch.start" -> start(args);
            case "stitch.next" -> next();
            case "stitch.accept" -> accept(args);
            case "stitch.result" -> result();
            default -> throw new PlanError("No hook '" + hook + "' is registered");
        };
    }

    /** Blank when the session is ready; otherwise why the plan is invalid. */
    private String start(Object args) {
        if (session != null) throw new PlanError("stitch.start was called twice");
        try {
            session = new StitchSession(model, OrderToCashWorkflowModel.customerFulfilment(model, integer(map(args, "args").get("customerId"), "customerId")));
            return "";
        } catch (StitchingException e) {
            return e.getMessage();
        }
    }

    /** {complete, reads: [{nodeId, taskQueue, intent}]}: the reads whose parent has answered. */
    private Map<String, Object> next() {
        var s = started();
        try {
            wave = s.isComplete() ? List.of() : s.next();
        } catch (StitchingException e) {
            throw new PlanError(e.getMessage());
        }
        var reads = new ArrayList<Object>();
        for (var r : wave) {
            var m = new LinkedHashMap<String, Object>();
            m.put("nodeId", r.nodeId());
            m.put("taskQueue", r.taskQueue());
            m.put("intent", r.toIntent());
            reads.add(m);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("complete", s.isComplete());
        out.put("reads", reads);
        return out;
    }

    /** Takes the answers to the last wave, in the same order; blank when all were accepted, otherwise the rejection. */
    private String accept(Object args) {
        var s = started();
        var answers = list(map(args, "args").get("answers"), "answers");
        if (answers.size() != wave.size()) throw new PlanError("stitch.accept got " + answers.size() + " answers for " + wave.size() + " reads");
        try {
            for (int i = 0; i < wave.size(); i++)
                s.accept(wave.get(i), new DomainReadResponse(wave.get(i).nodeId(), rowsOf(wave.get(i).nodeId(), answers.get(i))));
            return "";
        } catch (StitchingException e) {
            return e.getMessage();
        }
    }

    /** {rows, truncated}: the joined root rows and the nodes whose read came back full. */
    private Map<String, Object> result() {
        try {
            var r = started().result();
            var out = new LinkedHashMap<String, Object>();
            out.put("rows", new ArrayList<Object>(r.rows()));
            out.put("truncated", new ArrayList<Object>(r.truncated()));
            return out;
        } catch (StitchingException e) {
            throw new PlanError(e.getMessage());
        }
    }

    private StitchSession started() {
        if (session == null) throw new PlanError("stitch.start has not run");
        return session;
    }

    /** A domain answers {data: {rows: [...]}}; anything else is a rejected answer, as in the handwritten workflow. */
    private static List<Map<String, Object>> rowsOf(String nodeId, Object answer) {
        var data = answer instanceof Map<?, ?> a ? a.get("data") : null;
        if (!(data instanceof Map<?, ?> d) || !(d.get("rows") instanceof List<?> raw))
            throw new StitchingException("Read " + nodeId + " answered without a rows list.");
        var rows = new ArrayList<Map<String, Object>>();
        for (var item : raw) {
            if (!(item instanceof Map<?, ?> m)) throw new StitchingException("Read " + nodeId + " answered a row that is not an object.");
            var row = new LinkedHashMap<String, Object>();
            m.forEach((k, v) -> row.put(String.valueOf(k), v));
            rows.add(row);
        }
        return rows;
    }

    private static Map<?, ?> map(Object v, String what) {
        if (v instanceof Map<?, ?> m) return m;
        throw new PlanError(what + ": expected an object");
    }

    private static List<?> list(Object v, String what) {
        if (v instanceof List<?> l) return l;
        throw new PlanError(what + ": expected an array");
    }

    private static int integer(Object v, String what) {
        if (v instanceof BigDecimal d) return d.intValueExact();
        if (v instanceof Number n) return n.intValue();
        throw new PlanError(what + ": expected a number");
    }
}
