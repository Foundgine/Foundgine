package com.foundgine.core.execution;

import static com.foundgine.core.execution.AccessConformance.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.AccessConformance.Predicate;
import com.foundgine.core.execution.mutation.ExecutionMutationIR;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.planning.mutation.*;

import java.util.*;

/**
 * The write half of the neutral contract. Mirrored in MutationAccess.cs; both run
 * src/conformance/access-write-vectors.json.
 */
public final class MutationConformance {
    private MutationConformance() {}

    /** The authority of one write batch, derived only from the authorized mutation IR. */
    public static final class Manifest {
        private final List<MutationOperation> operations;
        private final String contract;
        private final String authorization;
        private final String fingerprint;

        private Manifest(ExecutionMutationIR ir, SemanticPlanAuthorizationBinding binding) {
            operations = List.copyOf(ir.operations());
            contract = binding.contractFingerprint();
            authorization = binding.authorizationFingerprint();
            fingerprint = computeFingerprint(ir.requiredSecurityInvariants().stream().distinct().sorted().toList());
        }

        /** Refuses an operation that the authorizer did not write row rules for. */
        public static Manifest from(ExecutionMutationIR ir, SemanticPlanAuthorizationBinding binding) {
            Objects.requireNonNull(ir, "ir");
            Objects.requireNonNull(binding, "binding");
            if (ir.operations().isEmpty() || ir.operations().stream().anyMatch(x -> x.rowRules() == null))
                throw new IllegalStateException("Every operation of an authorized write carries its row rules.");
            // Values that flow between operations are read from the field sources, so the edges must agree with them.
            ir.validateDerivedDependencies();
            return new Manifest(ir, binding);
        }

        public String contractFingerprint() { return contract; }
        public String authorizationFingerprint() { return authorization; }
        public String fingerprint() { return fingerprint; }

        // Canonical text, mirrored in MutationAccess.cs.
        private String computeFingerprint(List<String> invariants) {
            var b = new StringBuilder("foundgine-mutation-manifest-v1");
            ExecutionManifest.text(b, contract);
            ExecutionManifest.text(b, authorization);
            invariants.forEach(x -> ExecutionManifest.text(b, x));
            for (var op : operations) {
                b.append("|op:").append(op.kind().name().toLowerCase(Locale.ROOT)).append(',')
                        .append(number(op.entity().id().value()));
                b.append("|set:");
                var fields = new ArrayList<>(op.fields());
                fields.sort((x, y) -> Long.compareUnsigned(
                        fieldOf(op.entity(), x.column()).value(), fieldOf(op.entity(), y.column()).value()));
                for (var value : fields) {
                    b.append(number(fieldOf(op.entity(), value.column()).value())).append('=');
                    var source = value.source();
                    if (source != null)
                        b.append('@').append(source.sourceOperationIndex()).append('.')
                                .append(number(source.sourceField().value()));
                    else b.append(ExecutionManifest.encodeValue(value.value()));
                    b.append(',');
                }
                b.append("|conflict:");
                if (op.conflictColumns() != null)
                    appendIds(b, op.conflictColumns().stream()
                            .map(x -> fieldOf(op.entity(), x).value()).toList());
                b.append("|return:");
                if (op.returnFields() != null)
                    appendIds(b, op.returnFields().stream().map(FieldId::value).toList());
                b.append("|filter:");
                ExecutionManifest.filter(b, op.filter());
                b.append("|target:");
                ExecutionManifest.predicate(b, op.rowRules().target());
                b.append("|values:");
                ExecutionManifest.predicate(b, op.rowRules().values());
                b.append("|related:");
                var related = new ArrayList<>(op.rowRules().related());
                related.sort((x, y) -> Long.compareUnsigned(x.relationship().value(), y.relationship().value()));
                for (var rule : related) {
                    b.append(number(rule.relationship().value())).append('=');
                    ExecutionManifest.predicate(b, rule.predicate());
                    b.append(',');
                }
            }
            return digest(b.toString());
        }

        private static void appendIds(StringBuilder b, List<Long> ids) {
            ids.stream().sorted(Long::compareUnsigned).forEach(x -> b.append(number(x)).append(','));
        }

        private static String number(long value) {
            return Long.toUnsignedString(value);
        }
    }

    public record Assignment(String column, Operand value) {}

    /**
     * One statement, request or in-memory step, with what it sets, limits, checks and returns. {@code onConflict}
     * is what an upsert sets when the row already exists, and is empty for every other write.
     */
    public record Step(
            String kind, String object, List<Assignment> assignments, List<Assignment> onConflict, Predicate condition,
            Predicate newValueRule, List<String> conflictColumns, List<String> returning) {
        public Step {
            assignments = List.copyOf(assignments);
            onConflict = List.copyOf(onConflict);
            conflictColumns = List.copyOf(conflictColumns);
            returning = List.copyOf(returning);
        }
    }

    public record Description(boolean atomic, List<String> objects, List<String> functions, List<Step> steps) {
        public Description {
            objects = List.copyOf(objects);
            functions = List.copyOf(functions);
            steps = List.copyOf(steps);
        }
    }

    public record Inspection(Description description, String reason) {}

    public interface WriteInspector extends ArtifactInspector {
        Inspection inspectWrite(Object artifact);
    }

    static FieldId fieldOf(MutationEntitySchema entity, ColumnId column) {
        var fields = entity.fields().entrySet().stream()
                .filter(x -> column.equals(x.getValue())).map(Map.Entry::getKey).toList();
        if (fields.size() != 1)
            throw new IllegalStateException("A column of '" + entity.name() + "' has no single field.");
        return fields.get(0);
    }

    static Set<String> contextPaths(Manifest manifest, Registration r, Description d) {
        var paths = new TreeSet<String>();
        for (var step : d.steps()) {
            AccessConformance.collect(step.condition(), paths);
            AccessConformance.collect(step.newValueRule(), paths);
            step.assignments().forEach(x -> AccessConformance.collect(x.value(), paths));
            step.onConflict().forEach(x -> AccessConformance.collect(x.value(), paths));
        }
        if (!AccessConformance.verified(r, Guarantee.PREDICATES))
            for (var op : manifest.operations) {
                AccessConformance.collect(op.rowRules().target(), paths, 0);
                AccessConformance.collect(op.rowRules().values(), paths, 0);
            }
        return paths;
    }

    static void verify(Manifest manifest, Registration r, Description d) {
        checkCapabilities(r);
        var predicates = verified(r, Guarantee.PREDICATES);
        var operations = manifest.operations;

        if (operations.size() > MAX_NODES || d.steps().size() > MAX_NODES || d.objects().size() > MAX_ITEMS
                || d.functions().size() > MAX_ITEMS
                || d.steps().stream().anyMatch(x -> x.assignments().size() > MAX_ITEMS || x.onConflict().size() > MAX_ITEMS
                        || x.returning().size() > MAX_ITEMS || x.conflictColumns().size() > MAX_ITEMS))
            throw reject("access.limit", "Too many steps, objects or columns.");
        var budget = new int[] {MAX_PREDICATES};
        for (var step : d.steps()) {
            measure(step.condition(), 0, budget);
            measure(step.newValueRule(), 0, budget);
        }

        if (verified(r, Guarantee.FUNCTIONS) && !d.functions().isEmpty())
            throw reject("access.function.refused", "No function is declared.");
        if (d.steps().size() != operations.size())
            throw reject("access.scope.mismatch", "Steps do not match the authorized operations.");
        if (operations.size() > 1 && !d.atomic())
            throw reject("access.atomicity", "A batch must be applied as one unit.");

        var entities = operations.stream()
                .map(op -> single(r.binding().entities().stream()
                        .filter(x -> x.entity().equals(op.entity().id())).toList()))
                .toList();

        for (int i = 0; i < operations.size(); i++) {
            var op = operations.get(i);
            var step = d.steps().get(i);
            var rules = op.rowRules();
            var entity = entities.get(i);
            if (rules.related().stream().anyMatch(x -> x.predicate() != null))
                throw reject("access.manifest.unsupported", "Related-row rules are not supported.");
            if (op.kind() == MutationKind.CREATE && op.filter() != null
                    || op.kind() == MutationKind.DELETE && !op.fields().isEmpty()
                    || (op.kind() == MutationKind.UPDATE || op.kind() == MutationKind.DELETE) && op.filter() == null
                    || op.kind() == MutationKind.UPSERT
                            && (op.conflictColumns() == null || op.conflictColumns().isEmpty()))
                throw reject("access.manifest.unsupported", "The operation is not well formed.");

            if (!step.kind().equals(op.kind().name().toLowerCase(Locale.ROOT)))
                throw reject("access.operation", "Step " + i + " is another kind of write.");
            if (!step.object().equals(entity.object()))
                throw reject("access.object.undeclared", "Step " + i + " writes '" + step.object() + "'.");

            var expected = new HashMap<String, Operand>();
            for (var field : op.fields()) {
                var column = column(entity, fieldOf(op.entity(), field.column()));
                Operand operand;
                var source = field.source();
                if (source != null) {
                    if (source.sourceOperationIndex() < 0 || source.sourceOperationIndex() >= i)
                        throw reject("access.manifest.unsupported", "A value refers to a later operation.");
                    operand = new Operand("result", source.sourceOperationIndex(),
                            column(entities.get(source.sourceOperationIndex()), source.sourceField()));
                } else {
                    operand = new Operand("value", 0, ExecutionManifest.encodeValue(field.value()));
                }
                if (expected.put(column, operand) != null)
                    throw reject("access.manifest.unsupported", "A column is assigned twice.");
            }
            if (!sameAssignments(expected, step.assignments()))
                throw reject("access.assignment.mismatch", "Step " + i + " sets other values.");

            var conflicts = op.conflictColumns() == null ? List.<String>of()
                    : op.conflictColumns().stream().map(x -> column(entity, fieldOf(op.entity(), x))).toList();
            var updated = new HashMap<String, Operand>();
            if (op.kind() == MutationKind.UPSERT) {
                updated.putAll(expected);
                conflicts.forEach(updated::remove);
            }
            if (!sameAssignments(updated, step.onConflict()))
                throw reject("access.assignment.mismatch", "Step " + i + " changes an existing row differently.");
            if (!sameColumns(conflicts, step.conflictColumns()))
                throw reject("access.conflict.mismatch", "Step " + i + " identifies rows differently.");
            var returning = op.returnFields() == null ? List.<String>of()
                    : op.returnFields().stream().map(x -> column(entity, x)).toList();
            if (!sameColumns(returning, step.returning()))
                throw reject("access.output.unauthorized", "Step " + i + " returns other columns.");

            if (!predicates) continue;
            var parts = new ArrayList<Predicate>();
            if (rules.target() != null && op.kind() != MutationKind.CREATE)
                parts.add(rule(rules.target(), i, entity, 0));
            if (op.filter() != null) parts.add(filter(op.filter(), i, entity, 0));
            var condition = parts.isEmpty() ? null : parts.size() == 1 ? parts.get(0) : group("and", parts);
            if (!canonical(condition).equals(canonical(step.condition())))
                throw reject("access.predicate.mismatch", "Step " + i + " condition differs.");
            var values = rules.values() == null ? null : rule(rules.values(), i, entity, 0);
            if (!canonical(values).equals(canonical(step.newValueRule())))
                throw reject("access.predicate.mismatch", "Step " + i + " new-value rule differs.");
        }

        var written = new HashSet<String>();
        entities.forEach(x -> written.add(x.object()));
        if (!written.equals(new HashSet<>(d.objects())))
            throw reject("access.object.undeclared", "The artifact touches an object outside the manifest.");
    }

    private static boolean sameAssignments(Map<String, Operand> expected, List<Assignment> actual) {
        return actual.size() == expected.size()
                && actual.stream().map(Assignment::column).distinct().count() == expected.size()
                && actual.stream().allMatch(x -> x.value().equals(expected.get(x.column())));
    }

    private static boolean sameColumns(List<String> expected, List<String> actual) {
        var set = new HashSet<>(expected);
        return actual.size() == set.size() && set.equals(new HashSet<>(actual));
    }
}
