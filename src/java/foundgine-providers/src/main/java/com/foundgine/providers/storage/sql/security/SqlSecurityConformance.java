package com.foundgine.providers.storage.sql.security;

import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;
import com.foundgine.core.execution.*;
import com.foundgine.core.semantic.security.*;
import com.foundgine.providers.storage.sql.*;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Structural conformance checks for compiled SQL plans. */
public final class SqlSecurityConformance {
    private SqlSecurityConformance() {}

    public record SqlSecurityConformanceResult(
            List<String> required, List<String> satisfied, List<String> violations) {
        public boolean isSatisfied() {
            return violations.isEmpty();
        }

        public void ensureSatisfied() {
            if (!isSatisfied())
                throw new IllegalStateException(
                        "SQL security conformance failed: " + String.join("; ", violations));
        }
    }

    public static SqlSecurityConformanceResult verify(ExecutionIR ir, SqlPlan plan) {
        Objects.requireNonNull(ir);
        Objects.requireNonNull(plan);
        List<String> required =
                ir.requiredSecurityInvariants().stream().distinct().sorted().toList();
        List<String> satisfied = new ArrayList<>(), violations = new ArrayList<>();
        ExecutionManifest manifest = ExecutionManifest.from(ir);
        if (plan.manifest() == null || !plan.manifest().fingerprint().equals(manifest.fingerprint()))
            violations.add("execution.manifest is missing or does not match the authorized Execution IR.");
        verifyManifestProjection(manifest, plan, violations);
        plan.originViolation().ifPresent(violations::add);
        for (String invariant : required) {
            if (!SecurityInvariantRegistry.contains(invariant)) {
                violations.add("Unknown security invariant '" + invariant + "'.");
                continue;
            }
            switch (invariant) {
                case SecurityInvariantIds.AUTHORIZATION_REQUIRED,
                        SecurityInvariantIds.RUNTIME_AUTHORIZATION ->
                        verifyAuthorization(invariant, manifest, plan, satisfied, violations);
                case SecurityInvariantIds.PARAMETERIZED_VALUES ->
                        verifyParameterized(plan, satisfied, violations);
                case SecurityInvariantIds.FIELD_VISIBILITY ->
                        verifyFields(manifest, plan, satisfied, violations);
                case SecurityInvariantIds.RELATIONSHIP_VISIBILITY ->
                        verifyRelationships(ir, plan, satisfied, violations);
                case SecurityInvariantIds.PLAN_CACHE_CONTEXT_ISOLATION ->
                        verifyContext(ir, plan, satisfied, violations);
                default ->
                        violations.add(
                                "Invariant '"
                                        + invariant
                                        + "' requires a provider-specific conformance check and"
                                        + " cannot be inferred from SqlPlan alone.");
            }
        }
        return new SqlSecurityConformanceResult(required, satisfied, violations);
    }

    public static void ensureSatisfied(ExecutionIR ir, SqlPlan plan) {
        verify(ir, plan).ensureSatisfied();
    }

    private static void verifyAuthorization(
            String invariant, ExecutionManifest manifest, SqlPlan plan, List<String> s, List<String> v) {
        if (plan.authorization() == null || plan.authorization().isEmpty()) {
            v.add(invariant + " requires at least one compiled authorization predicate.");
            return;
        }
        long distinctNodeIds = plan.authorization().stream().map(SqlAuthorizationPredicate::nodeId).distinct().count();
        if (distinctNodeIds != plan.authorization().size()) {
            v.add(invariant + " produced duplicate authorization predicates for the same execution node.");
            return;
        }
        Map<Integer, com.foundgine.core.abstractions.AuthorizationPredicate> expected = new HashMap<>();
        manifest.nodes().stream().filter(x -> x.rowRule() != null)
                .forEach(x -> expected.put(x.id(), x.rowRule()));
        Map<Integer, com.foundgine.core.abstractions.AuthorizationPredicate> actual = new HashMap<>();
        plan.authorization().forEach(x -> actual.put(x.nodeId(), x.predicate()));
        if (!expected.equals(actual)) {
            v.add(invariant + " compiled authorization predicates do not exactly match the authorized Execution IR.");
            return;
        }
        long distinct =
                plan.authorization().stream()
                        .map(SqlAuthorizationPredicate::nodeId)
                        .distinct()
                        .count();
        if (distinct != plan.authorization().size()) {
            v.add(
                    invariant
                            + " produced duplicate authorization predicates for the same execution"
                            + " node.");
            return;
        }
        if (invariant.equals(SecurityInvariantIds.RUNTIME_AUTHORIZATION)) {
            var ps =
                    plan.effectiveParameters().stream()
                            .filter(x -> x.name().startsWith("auth"))
                            .toList();
            if (ps.isEmpty()
                    || ps.stream()
                            .anyMatch(
                                    x ->
                                            (x.contextPath() == null || x.contextPath().isBlank())
                                                    && x.value() == null)) {
                v.add(
                        "authorization.runtime requires authorization context values to remain"
                                + " bound parameters.");
                return;
            }
        }
        s.add(invariant);
    }

    private static void verifyParameterized(SqlPlan p, List<String> s, List<String> v) {
        if (p.effectiveParameters() == null) {
            v.add("execution.parameterized-values requires a parameter binding collection.");
            return;
        }
        if (p.effectiveParameters().stream()
                .anyMatch(x -> x.name() == null || x.name().isBlank())) {
            v.add("execution.parameterized-values contains an unnamed parameter binding.");
            return;
        }
        s.add(SecurityInvariantIds.PARAMETERIZED_VALUES);
    }

    private static void verifyFields(ExecutionManifest manifest, SqlPlan p, List<String> s, List<String> v) {
        if (p.columns().isEmpty()) {
            v.add("visibility.field requires an explicit SQL column projection.");
            return;
        }
        if (p.columns().stream()
                .anyMatch(x -> x.columnName() == null || x.columnName().isBlank())) {
            v.add("visibility.field contains an SQL projection without a mapped storage column.");
            return;
        }
        s.add(SecurityInvariantIds.FIELD_VISIBILITY);
    }

    private static void verifyManifestProjection(ExecutionManifest manifest, SqlPlan plan, List<String> violations) {
        Set<String> expected = new HashSet<>();
        for (var node : manifest.nodes())
            for (var field : node.fields()) expected.add(node.id() + "|" + node.entityId().value() + "|" + field.value());
        Set<String> allColumns = new HashSet<>(), ordinaryColumns = new HashSet<>();
        for (var column : plan.columns()) {
            String key = column.nodeId() + "|" + column.entityId().value() + "|" + column.fieldId().value();
            allColumns.add(key);
            if (!column.isCursor()) ordinaryColumns.add(key);
        }
        if (allColumns.size() != plan.columns().size() || !allColumns.containsAll(expected)
                || !expected.containsAll(ordinaryColumns))
            violations.add("execution.manifest SQL projection contains missing, duplicate or unauthorized fields.");

        // Cursor columns outside the caller's projection, including the implicit primary-key tie-breaker, must
        // use the reserved alias namespace. A requested field that also builds the cursor keeps its name.
        if (plan.columns().stream().filter(x -> x.isCursor()
                        && !expected.contains(x.nodeId() + "|" + x.entityId().value() + "|" + x.fieldId().value()))
                .anyMatch(x -> !x.resultName().startsWith("__fg_cursor_")))
            violations.add("execution.manifest contains a cursor value exposed outside the reserved hidden-column namespace.");
    }

    private static void verifyRelationships(
            ExecutionIR ir, SqlPlan p, List<String> s, List<String> v) {
        List<ExecutionIRNode> nodes = flatten(ir.root());
        Set<Integer> projected = new HashSet<>();
        p.columns().forEach(x -> projected.add(x.nodeId()));
        if (nodes.stream().anyMatch(x -> !x.children().isEmpty()) && projected.isEmpty()) {
            v.add("visibility.relationship requires an explicit projected execution shape.");
            return;
        }
        s.add(SecurityInvariantIds.RELATIONSHIP_VISIBILITY);
    }

    private static void verifyContext(
            ExecutionIR ir, SqlPlan p, List<String> s, List<String> v) {
        // A reusable plan carries context paths, never context values. This is a structural
        // check: without parsing the SQL it cannot detect a value written into the command text
        // as a literal next to a placeholder that is also used.
        var bindings =
                p.effectiveParameters().stream().filter(b -> b.contextPath() != null).toList();
        if (bindings.stream().anyMatch(b -> b.value() != null)) {
            v.add(
                    "planning.cache-context-isolation found a context value embedded in a plan"
                            + " parameter.");
            return;
        }
        if (bindings.stream()
                .anyMatch(
                        b ->
                                !Pattern.compile("@" + Pattern.quote(b.name()) + "(?![A-Za-z0-9_])")
                                        .matcher(p.commandText())
                                        .find())) {
            v.add(
                    "planning.cache-context-isolation found a context binding that CommandText does"
                            + " not use.");
            return;
        }
        var bound = bindings.stream().map(b -> b.contextPath()).collect(Collectors.toSet());
        var required = new ArrayList<String>();
        for (var node : flatten(ir.root())) collectContextPaths(node.authorization(), required);
        if (!bound.containsAll(required)) {
            v.add(
                    "planning.cache-context-isolation found an authorization context value without a"
                            + " parameter binding.");
            return;
        }
        s.add(SecurityInvariantIds.PLAN_CACHE_CONTEXT_ISOLATION);
    }

    private static void collectContextPaths(AuthorizationPredicate node, List<String> paths) {
        if (node == null) return;
        if (node.kind() == AuthorizationPredicateKind.MEMBER_ACCESS
                && node.left() != null
                && node.left().kind() == AuthorizationPredicateKind.CONTEXT_PARAMETER)
            paths.add(node.left().name() + "." + node.name());
        collectContextPaths(node.left(), paths);
        collectContextPaths(node.right(), paths);
    }

    private static void collectAuthorization(
            ExecutionIRNode node,
            Map<Integer, com.foundgine.core.abstractions.AuthorizationPredicate> result) {
        if (node.authorization() != null) result.put(node.id(), node.authorization());
        for (var child : node.children()) collectAuthorization(child, result);
    }

    private static List<ExecutionIRNode> flatten(ExecutionIRNode n) {
        List<ExecutionIRNode> r = new ArrayList<>();
        r.add(n);
        for (var c : n.children()) r.addAll(flatten(c));
        return r;
    }
}
