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

    public StitchSession(WorkflowModel model, ExecutionGraph graph) {
        this.model = model;
        this.graph = graph;
    }

    public boolean isComplete() { return rows.size() == graph.nodes().size(); }

    public List<DomainRead> next() {
        var reads = new ArrayList<DomainRead>();
        for (GraphNode node : graph.nodes()) { // parents always precede their children
            if (rows.containsKey(node.id()) || issued.containsKey(node.id())) continue;
            List<Map.Entry<String, Object>> where = node.where();
            if (node.parentId() != null) {
                var parentRows = rows.get(node.parentId());
                if (parentRows == null) continue;
                var keys = new LinkedHashMap<String, Object>();
                for (var r : parentRows) {
                    var v = r.get(node.link().fromField());
                    if (v != null && keys.size() < ExecutionGraph.MAX_IN) keys.putIfAbsent(normalize(v), v);
                }
                if (keys.isEmpty()) { rows.put(node.id(), new ArrayList<>()); continue; } // nothing to join: no read
                var values = new ArrayList<>(keys.values());
                var bound = new ArrayList<>(node.where());
                bound.add(Map.entry(node.link().toField(), values.size() == 1 ? values.get(0) : (Object) values));
                where = bound;
            }
            var read = new DomainRead(node.id(), node.domain(), model.domain(node.domain()).taskQueue(), node.entity().name(),
                node.select(), where, node.take());
            issued.put(node.id(), read);
            reads.add(read);
        }
        return reads;
    }

    public void accept(DomainRead read, DomainReadResponse response) {
        var known = issued.get(read.nodeId());
        if (known == null || known != read) throw new StitchingException("Read " + read.nodeId() + " was not issued by this session.");
        if (rows.containsKey(read.nodeId())) throw new StitchingException("Read " + read.nodeId() + " was answered twice.");
        if (!response.nodeId().equals(read.nodeId()))
            throw new StitchingException("Response for " + response.nodeId() + " given to read " + read.nodeId() + ".");
        var what = read.domain() + "." + read.entity() + " (" + read.nodeId() + ")";
        if (response.rows().size() > read.take())
            throw new StitchingException(what + ": " + response.rows().size() + " rows came back for take " + read.take() + ".");
        for (var row : response.rows())
            for (var field : read.select())
                if (!row.containsKey(field)) throw new StitchingException(what + ": a row lacks the selected field '" + field + "'.");
        rows.put(read.nodeId(), new ArrayList<>(response.rows()));
        if (response.rows().size() >= read.take()) truncated.add(read.nodeId());
    }

    public StitchedResult result() {
        if (!isComplete()) throw new StitchingException("Not every read has been answered.");
        var root = graph.root();
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows.get(root.id())) out.add(assemble(root, r));
        return new StitchedResult(out, List.copyOf(truncated));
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
