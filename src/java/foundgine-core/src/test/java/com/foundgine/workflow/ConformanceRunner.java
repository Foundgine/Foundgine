package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import com.foundgine.workflow.StitchSession.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;

/**
 * Runs conformance/workflow-stitching.v1.json: {@code java ConformanceRunner <fixture.json>}. The C# runner
 * (tests/Foundgine.Workflow.Conformance) runs the same file; a case passes when the canonical JSON of what this
 * implementation produced equals the canonical JSON of the fixture's expectation. No dependencies, no test framework.
 */
public final class ConformanceRunner {
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        var root = map(Json.parse(Files.readString(Path.of(args[0]))));
        if (!"foundgine.workflow-stitching-conformance.v1".equals(root.get("schema"))) throw new IllegalStateException("Not a conformance fixture.");
        var model = WorkflowModelJson.fromValue(root.get("model"));

        for (var c : cases(root, "planCases")) check("plan: ", c, () -> planCase(model, c));
        for (var c : cases(root, "stitchCases")) check("stitch: ", c, () -> stitchCase(model, c));
        for (var c : cases(root, "evidenceCases")) check("evidence: ", c, () -> evidenceCase(model, c));
        for (var c : cases(root, "evidenceVerifyCases")) check("evidence verify: ", c, () -> StitchEvidence.verify(c.get("document")));
        for (var c : cases(root, "modelCases")) check("model: ", c, () -> modelCase(c));
        for (var c : cases(root, "vocabularyCases")) check("vocabulary: ", c, () -> vocabularyCase(c));

        // Optional: real documents after the fixture. Each prints a SHA-256 of what was read; the C# runner prints the same
        // line for the same file, so scripts/workflow-conformance.sh can compare them.
        for (int i = 1; i < args.length; i++) loadFile(args[i]);

        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void loadFile(String file) {
        var name = Path.of(file).getFileName().toString();
        try {
            var text = Files.readString(Path.of(file));
            var doc = map(Json.parse(text));
            Object value;
            if (WorkflowModelJson.SCHEMA.equals(doc.get("schema"))) value = WorkflowModelJson.toValue(WorkflowModelJson.fromValue(doc));
            else if (VocabularyContract.SCHEMA.equals(doc.get("schema")))
                value = WorkflowModelJson.toValue(VocabularyContract.read(text, (String) doc.get("domain")));
            else throw new StitchingException("Unknown schema.");
            var sha = java.security.MessageDigest.getInstance("SHA-256")
                .digest(Json.canonical(value).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            System.out.println("LOADED " + name + " " + java.util.HexFormat.of().formatHex(sha));
            passed++;
        } catch (StitchingException | java.security.NoSuchAlgorithmException | java.io.IOException e) {
            failed++;
            System.out.println("FAIL load " + name + ": " + e.getMessage());
        }
    }

    private static void check(String kind, Map<String, Object> c, java.util.function.Supplier<Object> run) {
        var name = kind + c.get("name");
        String actual;
        try { actual = Json.canonical(run.get()); }
        catch (RuntimeException e) { actual = "CRASH " + e; }
        var expected = Json.canonical(c.get("expect"));
        if (actual.equals(expected)) { passed++; System.out.println("PASS " + name); }
        else {
            failed++;
            System.out.println("FAIL " + name + "\n  expected: " + expected + "\n  actual:   " + actual);
        }
    }

    // ---- a plan: the graph, or the error ----
    private static Object planCase(WorkflowModel model, Map<String, Object> c) {
        var out = new LinkedHashMap<String, Object>();
        try {
            var graph = build(model, map(c.get("plan")));
            out.put("graph", graph.nodes().stream().map(ConformanceRunner::nodeValue).toList());
        } catch (StitchingException e) { out.put("error", e.getMessage()); }
        return out;
    }

    private static ExecutionGraph build(WorkflowModel model, Map<String, Object> plan) {
        var from = map(plan.get("from"));
        var b = model.from((String) from.get("domain"), (String) from.get("entity"));
        for (var s : list(plan.get("steps"))) {
            var step = map(s);
            if (step.containsKey("select")) b.select(list(step.get("select")).stream().map(String.class::cast).toArray(String[]::new));
            else if (step.containsKey("where")) { var w = map(step.get("where")); b.where((String) w.get("field"), w.get("value")); }
            else if (step.containsKey("take")) b.take(((BigDecimal) step.get("take")).intValueExact());
            else if (step.containsKey("include")) b.include((String) step.get("include"));
            else if (step.containsKey("thenInclude")) b.thenInclude((String) step.get("thenInclude"));
            else throw new IllegalStateException("Unknown plan step " + step.keySet());
        }
        return b.build();
    }

    private static Map<String, Object> nodeValue(ExecutionGraph.GraphNode n) {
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
            return x;
        }).toList());
        m.put("take", n.take());
        return m;
    }

    // ---- a stitch: every wave of reads, then the result or the error ----
    private static Object stitchCase(WorkflowModel model, Map<String, Object> c) {
        var out = new LinkedHashMap<String, Object>();
        var waves = new ArrayList<Object>();
        out.put("reads", waves);
        var responses = list(c.get("responses"));
        try {
            var session = new StitchSession(model, build(model, map(c.get("plan"))));
            for (int round = 0; ; round++) {
                var next = session.next();
                if (next.isEmpty()) break;
                waves.add(next.stream().map(ConformanceRunner::readValue).toList());
                if (round >= responses.size()) break;
                for (var r : list(responses.get(round))) {
                    var resp = map(r);
                    var nodeId = (String) resp.get("nodeId");
                    var readId = resp.containsKey("read") ? (String) resp.get("read") : nodeId;
                    var read = next.stream().filter(x -> x.nodeId().equals(readId)).findFirst()
                        .orElseThrow(() -> new IllegalStateException("Fixture answers unknown read " + readId));
                    session.accept(read, new DomainReadResponse(nodeId, rows(resp)));
                }
            }
            var result = session.result();
            var rv = new LinkedHashMap<String, Object>();
            rv.put("rows", result.rows());
            rv.put("truncated", result.truncated());
            out.put("result", rv);
        } catch (StitchingException e) { out.put("error", e.getMessage()); }
        return out;
    }

    // ---- evidence: the same run as a stitch, then the log it left and what the verifier says about it ----
    private static Object evidenceCase(WorkflowModel model, Map<String, Object> c) {
        var out = new LinkedHashMap<String, Object>();
        var responses = list(c.get("responses"));
        var session = new StitchSession(model, build(model, map(c.get("plan"))));
        try {
            for (int round = 0; ; round++) {
                var next = session.next();
                if (next.isEmpty() || round >= responses.size()) break;
                for (var r : list(responses.get(round))) {
                    var resp = map(r);
                    var nodeId = (String) resp.get("nodeId");
                    var readId = resp.containsKey("read") ? (String) resp.get("read") : nodeId;
                    var read = next.stream().filter(x -> x.nodeId().equals(readId)).findFirst()
                        .orElseThrow(() -> new IllegalStateException("Fixture answers unknown read " + readId));
                    if (resp.containsKey("fail")) session.readFailed(read, (String) resp.get("fail"));
                    else session.accept(read, new DomainReadResponse(nodeId, rows(resp)));
                }
            }
            session.result();
        } catch (StitchingException e) { out.put("error", e.getMessage()); }
        var doc = session.evidence().toValue();
        out.put("evidence", doc);
        out.put("problems", StitchEvidence.verify(Json.parse(Json.canonical(doc))));
        return out;
    }

    private static Map<String, Object> readValue(DomainRead r) {
        var m = new LinkedHashMap<String, Object>();
        m.put("nodeId", r.nodeId());
        m.put("domain", r.domain());
        m.put("taskQueue", r.taskQueue());
        m.put("intent", r.toIntent());
        return m;
    }

    private static List<Map<String, Object>> rows(Map<String, Object> resp) {
        var rows = new ArrayList<Map<String, Object>>();
        for (var r : list(resp.get("rows"))) rows.add(map(r));
        if (resp.containsKey("generate")) {
            var g = map(resp.get("generate"));
            int count = ((BigDecimal) g.get("count")).intValueExact();
            for (int i = 1; i <= count; i++) {
                var row = new LinkedHashMap<String, Object>(map(g.get("row")));
                row.put((String) g.get("field"), g.get("prefix") + Integer.toString(i));
                rows.add(row);
            }
        }
        return rows;
    }

    // ---- a model document ----
    private static Object modelCase(Map<String, Object> c) {
        var out = new LinkedHashMap<String, Object>();
        try {
            var model = WorkflowModelJson.fromValue(c.get("model"));
            if (map(c.get("expect")).containsKey("roundTrip"))
                out.put("roundTrip", Json.canonical(WorkflowModelJson.toValue(model)).equals(Json.canonical(c.get("model"))));
        } catch (StitchingException e) { out.put("error", e.getMessage()); }
        return out;
    }

    // ---- a published vocabulary ----
    private static Object vocabularyCase(Map<String, Object> c) {
        var out = new LinkedHashMap<String, Object>();
        try {
            var meta = VocabularyContract.read(Json.canonical(c.get("vocabulary")), (String) c.get("expectedDomain"));
            out.put("metadata", WorkflowModelJson.toValue(meta));
        } catch (StitchingException e) { out.put("error", e.getMessage()); }
        return out;
    }

    // ---- fixture access ----
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) { return (Map<String, Object>) o; }
    private static List<?> list(Object o) { return (List<?>) o; }
    private static List<Map<String, Object>> cases(Map<String, Object> root, String name) {
        var out = new ArrayList<Map<String, Object>>();
        for (var c : list(root.get(name))) out.add(map(c));
        return out;
    }
}
