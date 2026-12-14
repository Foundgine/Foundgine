package com.foundgine.workflow;

import com.foundgine.workflow.ExecutionGraph.GraphNode;
import java.util.*;

/**
 * Pure and deterministic (no I/O, clock or randomness). The workflow loops: {@link #next} gives the reads whose parent has
 * answered, the workflow runs them as activities, {@link #accept} takes each answer, and {@link #result} joins the rows once
 * every node has answered. A parent key is only ever bound as a whole value into a filter, never into text.
 */
public final class StitchSession {
    /** One read to send to the domain's task queue. {@link #toIntent} is the open-intent read grammar both domains accept. */
    public record DomainRead(String nodeId, String domain, String taskQueue, String entity, List<String> select,
                             List<Map.Entry<String, Object>> where, int take) {
        public Map<String, Object> toIntent() {
            var intent = new LinkedHashMap<String, Object>();
            intent.put("read", entity);
            intent.put("select", new ArrayList<>(select));
            intent.put("take", take);
            if (!where.isEmpty()) {
                var w = new LinkedHashMap<String, Object>();
                for (var e : where) w.put(e.getKey(), e.getValue());
                intent.put("where", w);
            }
            return intent;
        }
    }

    public record DomainReadResponse(String nodeId, List<Map<String, Object>> rows) {}

    /** Root rows, each carrying its children under the link names; {@code truncated} lists nodes whose read came back full, so rows may be missing. */
    public record StitchedResult(List<Map<String, Object>> rows, List<String> truncated) {}

    private final WorkflowModel model;
    private final ExecutionGraph graph;
    private final Map<String, List<Map<String, Object>>> rows = new HashMap<>();
    private final Map<String, DomainRead> issued = new HashMap<>();
    private final List<String> truncated = new ArrayList<>();
    /** Per node, the number of parent keys a cardinality-ONE read was bound to (absent when keys were dropped or the link is MANY). */
    private final Map<String, Integer> exactOneKeys = new HashMap<>();
    private final Set<String> failed = new HashSet<>();

    private final StitchEvidence evidence;

    public StitchSession(WorkflowModel model, ExecutionGraph graph) {
        this.model = model;
        this.graph = graph;
        this.evidence = new StitchEvidence(model, graph);
    }

    /** The hash-chained log of what this session has done so far; persist {@link StitchEvidence#toValue()}. */
    public StitchEvidence evidence() { return evidence; }

    public boolean isComplete() { return rows.size() == graph.nodes().size(); }

    public List<DomainRead> next() {
        var reads = new ArrayList<DomainRead>();
        for (GraphNode node : graph.nodes()) { // parents always precede their children
            if (rows.containsKey(node.id()) || issued.containsKey(node.id())) continue;
            List<Map.Entry<String, Object>> where = node.where();
            int boundKeys = 0, dropped = 0;
            List<Object> boundValues = null;
            if (node.parentId() != null) {
                var parentRows = rows.get(node.parentId());
                if (parentRows == null) continue;
                var keys = new LinkedHashMap<String, Object>();
                var seen = new HashSet<String>(); // distinct keys beyond MAX_IN, counted (never recorded) as dropped
                for (var r : parentRows) {
                    var v = r.get(node.link().fromField());
                    if (v == null) continue;
                    var k = normalize(v);
                    if (keys.containsKey(k)) continue;
                    if (keys.size() < ExecutionGraph.MAX_IN) keys.put(k, v); else seen.add(k);
                }
                if (keys.isEmpty()) { rows.put(node.id(), new ArrayList<>()); evidence.skipped(node); continue; } // nothing to join: no read
                var values = new ArrayList<>(keys.values());
                boundKeys = values.size();
                dropped = seen.size();
                boundValues = values;
                var bound = new ArrayList<>(node.where());
                bound.add(Map.entry(node.link().toField(), values.size() == 1 ? values.get(0) : (Object) values));
                where = bound;
            }
            var read = new DomainRead(node.id(), node.domain(), model.domain(node.domain()).taskQueue(), node.entity().name(),
                node.select(), where, node.take());
            if (node.link() != null && node.link().cardinality() == Cardinality.ONE && dropped == 0) exactOneKeys.put(node.id(), boundKeys);
            issued.put(node.id(), read);
            evidence.issued(read, node, boundKeys, dropped, boundValues);
            reads.add(read);
        }
        return reads;
    }

    public void accept(DomainRead read, DomainReadResponse response) {
        try {
            acceptChecked(read, response);
        } catch (StitchingException e) {
            evidence.rejected(read == null ? null : read.nodeId(), e.getMessage());
            throw e;
        }
    }

    private void acceptChecked(DomainRead read, DomainReadResponse response) {
        var known = issued.get(read.nodeId());
        if (known == null || known != read) throw new StitchingException("Read " + read.nodeId() + " was not issued by this session.");
        if (rows.containsKey(read.nodeId())) throw new StitchingException("Read " + read.nodeId() + " was answered twice.");
        if (failed.contains(read.nodeId())) throw new StitchingException("Read " + read.nodeId() + " failed and cannot be answered.");
        if (!response.nodeId().equals(read.nodeId()))
            throw new StitchingException("Response for " + response.nodeId() + " given to read " + read.nodeId() + ".");
        var what = read.domain() + "." + read.entity() + " (" + read.nodeId() + ")";
        if (response.rows().size() > read.take())
            throw new StitchingException(what + ": " + response.rows().size() + " rows came back for take " + read.take() + ".");
        for (var row : response.rows())
            for (var field : read.select())
                if (!row.containsKey(field)) throw new StitchingException(what + ": a row lacks the selected field '" + field + "'.");
        rows.put(read.nodeId(), new ArrayList<>(response.rows()));
        // A full read may be missing rows, except a cardinality-ONE read that came back with exactly one row per bound key.
        var full = response.rows().size() >= read.take()
            && !Integer.valueOf(response.rows().size()).equals(exactOneKeys.get(read.nodeId()));
        if (full) truncated.add(read.nodeId());
        evidence.answered(read, response.rows(), full);
    }

    /**
     * Records that the host refused an answer before it could reach {@link #accept} (for example the domain answered without a
     * rows list) and returns the exception to throw. The session is unchanged apart from the evidence.
     */
    public StitchingException rejectAnswer(DomainRead read, String reason) {
        evidence.rejected(read.nodeId(), reason);
        return new StitchingException(reason);
    }

    /**
     * Records that a read's activity failed (denied, timed out, retries exhausted). {@code errorType} is the failure's type,
     * such as {@code Unauthorized}; never pass its message, which may carry values. The read stays unanswered, so the stitch
     * cannot complete; the session refuses a later answer for it.
     */
    public void readFailed(DomainRead read, String errorType) {
        var known = issued.get(read.nodeId());
        if (known == null || known != read) throw new StitchingException("Read " + read.nodeId() + " was not issued by this session.");
        if (rows.containsKey(read.nodeId())) throw new StitchingException("Read " + read.nodeId() + " was already answered.");
        if (!failed.add(read.nodeId())) throw new StitchingException("Read " + read.nodeId() + " already failed.");
        evidence.failed(read.nodeId(), errorType);
    }

    public StitchedResult result() {
        if (!isComplete()) throw new StitchingException("Not every read has been answered.");
        var root = graph.root();
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows.get(root.id())) out.add(assemble(root, r));
        var result = new StitchedResult(out, List.copyOf(truncated));
        evidence.completed(result);
        return result;
    }

    private Map<String, Object> assemble(GraphNode node, Map<String, Object> row) {
        var output = new LinkedHashMap<String, Object>(row);
        for (var child : graph.childrenOf(node.id())) {
            var link = child.link();
            var parentKey = normalize(row.get(link.fromField()));
            var matches = new ArrayList<Object>();
            if (!parentKey.isEmpty())
                for (var c : rows.get(child.id()))
                    if (normalize(c.get(link.toField())).equals(parentKey)) matches.add(assemble(child, c));
            output.put(link.name(), matches);
        }
        return output;
    }

    /** Equal keys compare equal whichever numeric type carried them. */
    static String normalize(Object value) {
        if (value == null) return "";
        if (value instanceof String s) return "s:" + s;
        if (value instanceof Boolean b) return "b:" + (b ? "1" : "0");
        if (value instanceof Number n) return "n:" + Json.number(n);
        return "o:" + value;
    }
}
