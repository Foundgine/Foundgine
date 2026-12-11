package com.foundgine.workflow;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Runtime contract for the compiler-generated workflows/workflow-mappings.v1.json catalogue. */
public final class CompiledSemanticWorkflow {
    private CompiledSemanticWorkflow() {}

    public record EvidenceReference(String name, String version) {}
    public record Relationship(String from, String name, String cardinality, String parentProperty, String childProperty) {}
    public record Step(String id, String operation, String model, String integration, String adapter, String provider,
                       String capability, List<String> select, List<String> joinFields, List<String> after, List<String> requiredClaims,
                       Map<String, String> inputBindings, Relationship via) {}
    public record Plan(String name, String description, EvidenceReference input, List<String> requiredClaims,
                       List<List<String>> waves, List<Step> steps) {}
    /**
     * One step invocation handed to the operation port. {@code securityContextReference} is the opaque, host-minted
     * reference the port resolves to a trusted execution scope; it is never a credential or claim set.
     */
    public record OperationCall(String workflow, Step step, Map<String, Object> inputEvidence,
                                Map<String, Object> filters, List<Object> parentKeys, String parentRelationship,
                                String securityContextReference) {
        public OperationCall(String workflow, Step step, Map<String, Object> inputEvidence,
                             Map<String, Object> filters, List<Object> parentKeys, String parentRelationship) {
            this(workflow, step, inputEvidence, filters, parentKeys, parentRelationship, null);
        }
    }
    public record Result(String workflow, Map<String, List<Map<String, Object>>> steps) {}

    @FunctionalInterface public interface Authorizer {
        void authorize(String securityContextReference, String workflow, Step step);
    }
    @FunctionalInterface public interface OperationExecutor {
        List<Map<String, Object>> execute(OperationCall call);
    }

    public static final class Catalog {
        private final Map<String, Plan> plans;
        private Catalog(Map<String, Plan> plans) { this.plans = Map.copyOf(plans); }
        public Plan get(String name) {
            var plan = plans.get(name);
            if (plan == null) throw new StitchingException("No compiled semantic workflow '" + name + "' is registered.");
            return plan;
        }

        @SuppressWarnings("unchecked")
        public static Catalog fromJson(String json) {
            var root = object(Json.parse(json));
            var entries = object(root.get("entries"));
            var plans = new LinkedHashMap<String, Plan>();
            for (var entry : entries.entrySet()) {
                var value = object(entry.getValue());
                EvidenceReference input = value.get("input") == null ? null : new EvidenceReference(
                        text(object(value.get("input")).get("name")), text(object(value.get("input")).get("version")));
                var steps = array(value.get("steps")).stream().map(CompiledSemanticWorkflow::parseStep).toList();
                var waves = array(value.get("waves")).stream().map(x -> strings(x)).toList();
                var plan = new Plan(entry.getKey(), value.get("description") instanceof String s ? s : "", input,
                        strings(value.get("requiredClaims")), waves, steps);
                validate(plan);
                if (plans.putIfAbsent(entry.getKey(), plan) != null)
                    throw new StitchingException("Duplicate compiled workflow '" + entry.getKey() + "'.");
            }
            if (plans.isEmpty()) throw new StitchingException("Compiled semantic workflow catalogue is empty.");
            return new Catalog(plans);
        }
    }

    private static Step parseStep(Object raw) {
        var s = object(raw);
        Relationship via = null;
        if (s.get("via") != null) {
            var v = object(s.get("via"));
            via = new Relationship(text(v.get("from")), text(v.get("relationship")), text(v.get("cardinality")),
                    text(v.get("parentProperty")), text(v.get("childProperty")));
        }
        var bindings = new TreeMap<String, String>();
        if (s.get("inputBindings") != null) object(s.get("inputBindings")).forEach((k, v) -> bindings.put(k, text(v)));
        return new Step(text(s.get("id")), text(s.get("operation")), text(s.get("model")), text(s.get("integration")),
                text(s.get("adapter")), text(s.get("provider")), text(s.get("capability")), strings(s.get("select")),
                strings(s.get("joinFields")), strings(s.get("after")), strings(s.get("requiredClaims")), Map.copyOf(bindings), via);
    }

    private static void validate(Plan plan) {
        if (plan.name() == null || plan.name().isBlank() || plan.steps().isEmpty() || plan.steps().size() > 64 || plan.waves().isEmpty())
            throw new StitchingException("Compiled semantic workflow has invalid identity, steps or waves.");
        if (plan.input() != null && (blank(plan.input().name()) || blank(plan.input().version())))
            throw new StitchingException("Workflow '" + plan.name() + "' has invalid input Evidence.");
        var byId = new LinkedHashMap<String, Step>();
        for (var step : plan.steps()) {
            if (blank(step.id()) || byId.putIfAbsent(step.id(), step) != null || !Set.of("read", "search").contains(step.operation())
                    || blank(step.model()) || !step.model().contains("@") || blank(step.integration()) || blank(step.adapter())
                    || blank(step.provider()) || blank(step.capability()) || step.select().isEmpty())
                throw new StitchingException("Workflow '" + plan.name() + "' has an invalid compiled step.");
            if (!step.inputBindings().isEmpty() && plan.input() == null)
                throw new StitchingException("Step '" + step.id() + "' binds input without declaring input Evidence.");
            if (step.via() != null && !step.after().contains(step.via().from()))
                throw new StitchingException("Step '" + step.id() + "' does not depend on its relationship parent.");
        }
        var seen = new HashSet<String>();
        for (var wave : plan.waves()) {
            if (wave.isEmpty()) throw new StitchingException("Workflow contains an empty dependency wave.");
            for (var id : wave) if (!byId.containsKey(id) || !seen.add(id))
                throw new StitchingException("Workflow has an unknown or repeated wave step '" + id + "'.");
            for (var id : wave) if (byId.get(id).after().stream().anyMatch(dep -> !seen.contains(dep) || wave.contains(dep)))
                throw new StitchingException("Workflow has an invalid dependency wave for '" + id + "'.");
        }
        if (seen.size() != byId.size() || byId.values().stream().anyMatch(s -> s.after().stream().anyMatch(x -> !byId.containsKey(x)))
                || byId.values().stream().anyMatch(s -> s.via() != null && !byId.containsKey(s.via().from())))
            throw new StitchingException("Workflow has missing steps or dependencies.");
    }

    public static Result execute(Catalog catalog, String workflow, String securityContextReference,
                                 EvidenceReference inputReference, Map<String, Object> inputEvidence,
                                 Authorizer authorizer, OperationExecutor operations, Executor parallelExecutor) {
        if (blank(securityContextReference) || inputEvidence == null || authorizer == null || operations == null || parallelExecutor == null)
            throw new IllegalArgumentException("Security context, Evidence, authorization, operation and executor ports are required.");
        var plan = catalog.get(workflow);
        if (plan.input() == null || !plan.input().equals(inputReference))
            throw new StitchingException("Workflow '" + workflow + "' requires input Evidence '" + (plan.input() == null ? "none" : plan.input().name() + "@" + plan.input().version()) + "'.");
        var byId = new HashMap<String, Step>(); plan.steps().forEach(s -> byId.put(s.id(), s));
        var results = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var wave : plan.waves()) {
            var futures = new ArrayList<CompletableFuture<Map.Entry<String, List<Map<String, Object>>>>>();
            for (var id : wave) {
                var step = byId.get(id);
                futures.add(CompletableFuture.supplyAsync(() -> {
                    authorizer.authorize(securityContextReference, workflow, step);
                    var filters = new TreeMap<String, Object>();
                    step.inputBindings().forEach((field, evidenceField) -> {
                        var value = inputEvidence.get(evidenceField);
                        if (value == null) throw new StitchingException("Input Evidence is missing required field '" + evidenceField + "'.");
                        filters.put(field, value);
                    });
                    List<Object> parentKeys = List.of();
                    if (step.via() != null) {
                        var parentRows = results.get(step.via().from());
                        if (parentRows == null) throw new StitchingException("Relationship parent has not completed.");
                        var keys = new LinkedHashMap<String, Object>();
                        for (var row : parentRows) {
                            var key = row.get(step.via().parentProperty());
                            if (key != null) keys.putIfAbsent(Json.canonical(key), key);
                        }
                        if (keys.size() > 50) throw new StitchingException("Relationship exceeds maximum of 50 parent keys.");
                        parentKeys = List.copyOf(keys.values());
                    }
                    if (step.via() != null && parentKeys.isEmpty()) return Map.entry(id, List.of());
                    var call = new OperationCall(workflow, step, inputEvidence, Map.copyOf(filters), parentKeys,
                            step.via() == null ? null : step.via().name(), securityContextReference);
                    var rows = operations.execute(call);
                    if (rows == null || rows.size() > 200) throw new StitchingException("Workflow step returned an invalid row count.");
                    for (var row : rows) for (var field : java.util.stream.Stream.concat(step.select().stream(), step.joinFields().stream()).toList()) if (!row.containsKey(field))
                        throw new StitchingException("Workflow step '" + id + "' returned a row without required field '" + field + "'.");
                    return Map.entry(id, List.copyOf(rows));
                }, parallelExecutor));
            }
            try { CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join(); }
            catch (java.util.concurrent.CompletionException failure) {
                if (failure.getCause() instanceof StitchingException stitching) throw stitching;
                throw failure;
            }
            futures.forEach(f -> { var entry = f.join(); results.put(entry.getKey(), entry.getValue()); });
        }
        return new Result(workflow, Map.copyOf(results));
    }

    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object x) {
        if (!(x instanceof Map<?, ?> map)) throw new StitchingException("Compiled semantic workflow expected an object.");
        return (Map<String, Object>) map;
    }
    @SuppressWarnings("unchecked") private static List<Object> array(Object x) {
        if (!(x instanceof List<?> list)) throw new StitchingException("Compiled semantic workflow expected an array.");
        return (List<Object>) list;
    }
    private static String text(Object x) { if (!(x instanceof String s)) throw new StitchingException("Compiled semantic workflow expected a string."); return s; }
    private static List<String> strings(Object x) { return x == null ? List.of() : array(x).stream().map(CompiledSemanticWorkflow::text).toList(); }
    private static boolean blank(String x) { return x == null || x.isBlank(); }
}
