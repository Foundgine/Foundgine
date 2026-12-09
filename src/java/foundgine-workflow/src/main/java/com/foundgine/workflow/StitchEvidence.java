package com.foundgine.workflow;

import com.foundgine.workflow.ExecutionGraph.GraphNode;
import com.foundgine.workflow.StitchSession.DomainRead;
import com.foundgine.workflow.StitchSession.StitchedResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * What a stitch did, as a hash-chained event log ({@code foundgine.stitch-evidence.v1}). A {@link StitchSession} records one
 * as it runs; the host persists {@link #toValue()} wherever it keeps evidence (workflow history, a table, an audit stream)
 * and {@link #verify} re-checks a stored copy later.
 *
 * <p>Pure and deterministic: no clock, randomness or I/O, so a replayed workflow rebuilds the same log byte for byte.
 * Timestamps belong to the store, not to the log. The log holds digests, counts and field names, never a row value, a join
 * key or a filter value, so keeping it does not copy tenant data. Each event carries {@code seq}, {@code prev} (the previous
 * event's {@code hash}; 64 zeros for the first) and {@code hash} = SHA-256 of the canonical JSON of
 * {@code {seq, type, data, prev}}; the document's {@code head} is the last hash. Editing, dropping or reordering an event
 * breaks the chain. The chain proves the integrity of what was recorded, not who recorded it: sign the head, or store it
 * where the writer cannot rewrite it, for that.
 *
 * <p>Event types: {@code planned} (first, once), {@code issued} (a read was handed out), {@code skipped} (a child had no
 * parent keys, so no read), {@code answered}, {@code failed} (the read's activity failed; only its error type is kept),
 * {@code rejected} (an answer was refused; the session stays usable) and
 * {@code completed} (last; nothing is recorded after it). The C# counterpart is StitchEvidence.cs; both run
 * {@code evidenceCases} and {@code evidenceVerifyCases} of conformance/workflow-stitching.v1.json, and
 * scripts/stitch_evidence_reference.py checks the same fixture independently.
 */
public final class StitchEvidence {
    public static final String SCHEMA = "foundgine.stitch-evidence.v1";
    public static final String GENESIS = "0".repeat(64);

    private final String modelDigest;
    private final String graphDigest;
    private final List<Map<String, Object>> events = new ArrayList<>();
    private String head = GENESIS;
    private boolean completed;

    StitchEvidence(WorkflowModel model, ExecutionGraph graph) {
        modelDigest = digest(WorkflowModelJson.toValue(model));
        graphDigest = digest(graphValue(graph));
        var nodes = new ArrayList<Object>();
        for (var n : graph.nodes()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("nodeId", n.id());
            m.put("domain", n.domain());
            m.put("entity", n.entity().name());
            m.put("parentId", n.parentId());
            m.put("link", n.link() == null ? null : n.link().name());
            nodes.add(m);
        }
        var data = new LinkedHashMap<String, Object>();
        data.put("modelDigest", modelDigest);
        data.put("graphDigest", graphDigest);
        data.put("nodes", nodes);
        append("planned", data);
    }

    public String modelDigest() { return modelDigest; }
    public String graphDigest() { return graphDigest; }

    /** Hash of the last event: one value that stands for the whole log. */
    public String head() { return head; }

    /** {@code completed}; else {@code failed} (a read's activity failed); else {@code rejected} (an answer was refused); else {@code running}. */
    public String status() { return statusOf(events.stream().map(e -> (String) e.get("type")).toList()); }

    public List<Map<String, Object>> events() { return Collections.unmodifiableList(events); }

    /** The document to persist: plain maps and lists; {@link Json#canonical} gives its stable text. */
    public Map<String, Object> toValue() {
        var doc = new LinkedHashMap<String, Object>();
        doc.put("schema", SCHEMA);
        doc.put("modelDigest", modelDigest);
        doc.put("graphDigest", graphDigest);
        doc.put("status", status());
        doc.put("events", events.stream().map(e -> (Object) new LinkedHashMap<>(e)).toList());
        doc.put("head", head);
        return doc;
    }

    // ---- recording, called by StitchSession ----

    void issued(DomainRead read, GraphNode node, int boundKeys, int keysDropped, List<Object> keys) {
        var data = new LinkedHashMap<String, Object>();
        data.put("nodeId", node.id());
        data.put("domain", node.domain());
        data.put("entity", node.entity().name());
        data.put("taskQueue", read.taskQueue());
        data.put("parentId", node.parentId());
        data.put("link", node.link() == null ? null : node.link().name());
        data.put("select", new ArrayList<>(read.select()));
        data.put("whereFields", read.where().stream().map(Map.Entry::getKey).toList());
        data.put("boundKeys", boundKeys);
        data.put("keysDropped", keysDropped);
        data.put("keysDigest", keys == null ? null : digest(keys));
        data.put("intentDigest", digest(read.toIntent()));
        append("issued", data);
    }

    void skipped(GraphNode node) {
        var data = new LinkedHashMap<String, Object>();
        data.put("nodeId", node.id());
        data.put("parentId", node.parentId());
        data.put("link", node.link().name());
        data.put("reason", "no parent keys");
        append("skipped", data);
    }

    void answered(DomainRead read, List<Map<String, Object>> rows, boolean truncated) {
        var data = new LinkedHashMap<String, Object>();
        data.put("nodeId", read.nodeId());
        data.put("rows", rows.size());
        data.put("take", read.take());
        data.put("truncated", truncated);
        data.put("rowsDigest", digest(rows));
        append("answered", data);
    }

    void failed(String nodeId, String errorType) {
        var data = new LinkedHashMap<String, Object>();
        data.put("nodeId", nodeId);
        data.put("errorType", errorType);
        append("failed", data);
    }

    /** The message names nodes, entities and field names only; it never carries a value. */
    void rejected(String nodeId, String reason) {
        if (completed) return;
        var data = new LinkedHashMap<String, Object>();
        data.put("nodeId", nodeId);
        data.put("reason", reason);
        append("rejected", data);
    }

    void completed(StitchedResult result) {
        if (completed) return;
        var value = new LinkedHashMap<String, Object>();
        value.put("rows", result.rows());
        value.put("truncated", result.truncated());
        var data = new LinkedHashMap<String, Object>();
        data.put("rows", result.rows().size());
        data.put("truncated", new ArrayList<>(result.truncated()));
        data.put("resultDigest", digest(value));
        append("completed", data);
        completed = true;
    }

    private void append(String type, Map<String, Object> data) {
        var e = new LinkedHashMap<String, Object>();
        e.put("seq", events.size());
        e.put("type", type);
        e.put("data", data);
        e.put("prev", head);
        e.put("hash", eventHash(e));
        head = (String) e.get("hash");
        events.add(e);
    }

    // ---- verification of a stored document ----

    /** Every problem found in a stored document, in a stable order; empty when the document is intact and well-formed. */
    public static List<String> verify(Object document) {
        var problems = new ArrayList<String>();
        if (!(document instanceof Map<?, ?> raw) || !SCHEMA.equals(raw.get("schema"))) {
            problems.add("Not a " + SCHEMA + " document.");
            return problems;
        }
        if (!(raw.get("events") instanceof List<?> events)) {
            problems.add("events must be a list.");
            return problems;
        }

        // 1. the chain
        var prev = GENESIS;
        for (int i = 0; i < events.size(); i++) {
            if (!(events.get(i) instanceof Map<?, ?> e) || !(e.get("type") instanceof String) || !(e.get("data") instanceof Map<?, ?>)) {
                problems.add("Event " + i + ": not an event.");
                prev = null;
                continue;
            }
            if (!(e.get("seq") instanceof Number n) || !Json.number(n).equals(Integer.toString(i)))
                problems.add("Event " + i + ": seq is " + show(e.get("seq")) + ", expected " + i + ".");
            if (prev == null || !prev.equals(e.get("prev"))) problems.add("Event " + i + ": prev does not match the previous event's hash.");
            if (!eventHash(e).equals(e.get("hash"))) problems.add("Event " + i + ": hash does not match its content.");
            prev = e.get("hash") instanceof String h ? h : null;
        }
        var last = events.isEmpty() ? GENESIS : (events.get(events.size() - 1) instanceof Map<?, ?> e ? e.get("hash") : null);
        if (!Objects.equals(last, raw.get("head"))) problems.add("head does not match the last event.");

        // 2. the lifecycle
        var types = new ArrayList<String>();
        var parentOf = new HashMap<String, String>();
        var issued = new HashSet<String>();
        var skipped = new HashSet<String>();
        var answered = new HashSet<String>();
        var failedReads = new HashSet<String>();
        boolean done = false;
        Map<?, ?> planned = null;
        for (int i = 0; i < events.size(); i++) {
            if (!(events.get(i) instanceof Map<?, ?> e) || !(e.get("type") instanceof String type) || !(e.get("data") instanceof Map<?, ?> data)) continue;
            types.add(type);
            var at = "Event " + i + ": ";
            if (i == 0 && !"planned".equals(type)) problems.add("The first event must be 'planned'.");
            if (done) problems.add(at + "follows 'completed'.");
            var node = data.get("nodeId") instanceof String s ? s : null;
            switch (type) {
                case "planned" -> {
                    if (i != 0) { problems.add(at + "'planned' may only be the first event."); break; }
                    planned = data;
                    if (data.get("nodes") instanceof List<?> nodes)
                        for (var x : nodes)
                            if (x instanceof Map<?, ?> m && m.get("nodeId") instanceof String id)
                                parentOf.put(id, m.get("parentId") instanceof String p ? p : null);
                }
                case "issued", "skipped" -> {
                    if (node == null || !parentOf.containsKey(node)) { problems.add(at + "read " + node + " is not in the plan."); break; }
                    if (issued.contains(node) || skipped.contains(node)) { problems.add(at + "read " + node + " is " + type + " twice."); break; }
                    var parent = parentOf.get(node);
                    if (parent != null && !answered.contains(parent) && !skipped.contains(parent))
                        problems.add(at + "read " + node + " is " + type + " before its parent " + parent + " was answered.");
                    ("issued".equals(type) ? issued : skipped).add(node);
                }
                case "answered" -> {
                    if (node == null || !issued.contains(node)) problems.add(at + node + " is answered without being issued.");
                    else if (failedReads.contains(node)) problems.add(at + node + " is answered after it failed.");
                    else if (!answered.add(node)) problems.add(at + node + " is answered twice.");
                }
                case "failed" -> {
                    if (node == null || !issued.contains(node)) problems.add(at + node + " failed without being issued.");
                    else if (answered.contains(node)) problems.add(at + node + " failed after it was answered.");
                    else if (!failedReads.add(node)) problems.add(at + node + " failed twice.");
                }
                case "rejected" -> { }
                case "completed" -> {
                    for (var id : parentOf.keySet())
                        if (!answered.contains(id) && !skipped.contains(id)) {
                            problems.add(at + "completed before every read was answered.");
                            break;
                        }
                    done = true;
                }
                default -> problems.add(at + "unknown type \"" + type + "\".");
            }
        }
        if (types.isEmpty()) problems.add("The first event must be 'planned'.");
        if (planned != null) {
            if (!Objects.equals(planned.get("modelDigest"), raw.get("modelDigest"))) problems.add("modelDigest disagrees with the planned event.");
            if (!Objects.equals(planned.get("graphDigest"), raw.get("graphDigest"))) problems.add("graphDigest disagrees with the planned event.");
        }
        var expected = statusOf(types);
        if (!expected.equals(raw.get("status"))) problems.add("status is " + show(raw.get("status")) + ", expected \"" + expected + "\".");
        return problems;
    }

    static String statusOf(List<String> types) {
        if (types.contains("completed")) return "completed";
        if (types.contains("failed")) return "failed";
        return types.contains("rejected") ? "rejected" : "running";
    }

    // ---- digests ----

    /** The graph as data: what each node reads, filters and joins on. */
    static List<Object> graphValue(ExecutionGraph graph) {
        var out = new ArrayList<Object>();
        for (var n : graph.nodes()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", n.id());
            m.put("domain", n.domain());
            m.put("entity", n.entity().name());
            m.put("parentId", n.parentId());
            m.put("link", n.link() == null ? null : n.link().name());
            m.put("select", n.select());
            m.put("where", n.where().stream().map(w -> {
                var x = new LinkedHashMap<String, Object>();
                x.put("field", w.getKey());
                x.put("value", w.getValue());
                return (Object) x;
            }).toList());
            m.put("take", n.take());
            out.add(m);
        }
        return out;
    }

    static String eventHash(Map<?, ?> e) {
        var m = new LinkedHashMap<String, Object>();
        for (var k : List.of("seq", "type", "data", "prev")) m.put(k, e.get(k));
        return digest(m);
    }

    /** SHA-256 (lower-case hex) of the canonical JSON of a value. */
    public static String digest(Object value) {
        try {
            var sha = MessageDigest.getInstance("SHA-256").digest(Json.canonical(value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String show(Object v) { return v instanceof String s ? "\"" + s + "\"" : Json.canonical(v); }

}
