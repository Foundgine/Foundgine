package com.foundgine.core.execution;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.planning.AggregateExecutionStrategyResolver;
import com.foundgine.core.semantic.query.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Provider-neutral conformance: an inspector says what an artifact will do, the verifier compares that with the
 * manifest, and only the host's gate can approve. Mirrored in AccessConformance.cs; both run
 * src/conformance/access-verifier-vectors.json.
 */
public final class AccessConformance {
    private AccessConformance() {}

    public static final String VERIFIER_VERSION = "foundgine-access-verifier-v1";

    /** Where one field of an entity is stored. {@code member} is its name in row rules. */
    public record StorageColumn(FieldId field, String member, String column) {}

    /**
     * {@code key} is the unique column a provider may add as the last sort term of a page. {@code cursorOutputs}
     * lets a page of this entity also return its sort values and key to build the page cursor. A cursor is encoded,
     * not encrypted, so set it only if the caller may learn those values, including fields that are sortable but
     * not selectable.
     */
    public record StorageEntity(EntityId entity, String object, List<StorageColumn> columns, String key,
            boolean cursorOutputs) {
        public StorageEntity {
            columns = List.copyOf(columns);
        }

        public StorageEntity(EntityId entity, String object, List<StorageColumn> columns, String key) {
            this(entity, object, columns, key, false);
        }

        public StorageEntity(EntityId entity, String object, List<StorageColumn> columns) {
            this(entity, object, columns, null);
        }
    }

    /** How a relationship is joined. An optional relationship keeps parents that have no child. */
    public record StorageRelationship(
            RelationshipId relationship, String parentColumn, String childColumn, boolean optional, EntityId target) {
        /** {@code target} is the child entity. Filters and ordering that read related rows need it. */
        public StorageRelationship(
                RelationshipId relationship, String parentColumn, String childColumn, boolean optional) {
            this(relationship, parentColumn, childColumn, optional, null);
        }
    }

    /** Host configuration: which physical objects each entity and relationship may use. */
    public record StorageBinding(List<StorageEntity> entities, List<StorageRelationship> relationships) {
        public StorageBinding {
            entities = List.copyOf(entities);
            relationships = List.copyOf(relationships);
        }

        public String fingerprint() {
            var b = new StringBuilder("foundgine-storage-binding-v1");
            var sorted = new ArrayList<>(entities);
            sorted.sort((x, y) -> Long.compareUnsigned(x.entity().value(), y.entity().value()));
            for (var e : sorted) {
                text(b.append('|').append(Long.toUnsignedString(e.entity().value())), e.object());
                if (e.key() != null) text(b.append('k'), e.key());
                if (e.cursorOutputs()) b.append('c');
                var columns = new ArrayList<>(e.columns());
                columns.sort((x, y) -> Long.compareUnsigned(x.field().value(), y.field().value()));
                for (var c : columns) {
                    text(b.append(',').append(Long.toUnsignedString(c.field().value())), c.member());
                    text(b, c.column());
                }
            }
            var joins = new ArrayList<>(relationships);
            joins.sort((x, y) -> Long.compareUnsigned(x.relationship().value(), y.relationship().value()));
            for (var r : joins) {
                text(b.append('|').append(Long.toUnsignedString(r.relationship().value())), r.parentColumn());
                text(b, r.childColumn());
                b.append(r.optional() ? '1' : '0');
                if (r.target() != null) b.append('t').append(Long.toUnsignedString(r.target().value()));
            }
            return digest(b.toString());
        }
    }

    public enum Join { ROOT, INNER, LEFT_OUTER }

    /**
     * A column of a node, a context path, or a value in the manifest's canonical encoding. "rows", "count", "min"
     * and "max" operands read related rows and carry the subquery that says which.
     */
    public record Operand(String kind, int node, String text, Subquery subquery) {
        public Operand(String kind, int node, String text) {
            this(kind, node, text, null);
        }
    }

    /**
     * The rows of {@code object} whose {@code column} equals {@code outer}, limited by {@code predicate}. Columns of
     * these rows have node -1 in a subquery, -2 in one nested in it, and so on, so that the names an artifact gives
     * them do not matter.
     */
    public record Subquery(String object, Operand outer, String column, Predicate predicate) {}

    /**
     * "and", "or", "not", a comparison (eq, neq, in, gt, gte, lt, lte) with two operands, or "exists" with a "rows"
     * operand on the left.
     */
    public record Predicate(String kind, List<Predicate> children, Operand left, Operand right) {
        public Predicate {
            children = List.copyOf(children);
        }
    }

    /** One object the artifact reads, with the condition that limits its rows. */
    public record Scope(
            int node, Integer parent, String object, Join join, String parentColumn, String childColumn,
            Predicate predicate, List<Order> orderedBy) {
        public Scope {
            orderedBy = List.copyOf(orderedBy);
        }
    }

    /** Sorting by a column, or by {@code aggregate} when the column is empty. */
    public record Order(String column, boolean descending, Operand aggregate) {
        public Order(String column, boolean descending) {
            this(column, descending, null);
        }
    }

    /**
     * A returned column. {@code cursor} marks a value returned only to build a page cursor; it may be an
     * {@code aggregate}, and then the column is empty.
     */
    public record Output(String name, int node, String column, boolean cursor, Operand aggregate) {
        public Output(String name, int node, String column) {
            this(name, node, column, false, null);
        }
    }

    /** What an artifact will actually do, in neutral terms. */
    public record Description(
            String operation, List<String> objects, List<String> functions, List<Scope> scopes,
            List<Output> outputs, Operand limit, Operand offset) {
        public Description(
                String operation, List<String> objects, List<String> functions, List<Scope> scopes,
                List<Output> outputs) {
            this(operation, objects, functions, scopes, outputs, null, null);
        }

        public Description {
            objects = List.copyOf(objects);
            functions = List.copyOf(functions);
            scopes = List.copyOf(scopes);
            outputs = List.copyOf(outputs);
        }
    }

    /** A description, or a reason code saying why the artifact cannot be proven. */
    public record Inspection(Description description, String reason) {
        public static Inspection unprovable(String reason) {
            return new Inspection(null, reason);
        }
    }

    public record ArtifactDigest(String artifact, String parameters) {}

    /** Supplied by a provider package and registered by the host. Must not be the compiler. */
    public interface ArtifactInspector {
        String dialect();

        ArtifactDigest digest(Object artifact);

        Inspection inspect(Object artifact);
    }

    public enum Guarantee { OBJECTS, PROJECTION, PREDICATES, JOINS, FUNCTIONS }

    public enum Level { UNSUPPORTED, VERIFIED, DELEGATED }

    /** The host's registration of one provider. */
    public record Registration(
            String provider, ArtifactInspector inspector, Map<Guarantee, Level> capabilities,
            StorageBinding binding, Set<Guarantee> acceptedDelegations) {
        public Registration {
            // Copied, so later changes to the caller's collections do not change the policy.
            capabilities = Map.copyOf(capabilities);
            acceptedDelegations = acceptedDelegations == null ? Set.of() : Set.copyOf(acceptedDelegations);
        }
    }

    public static final class RejectedException extends IllegalStateException {
        private final String code;

        RejectedException(String code, String detail) {
            super(code + ": " + detail);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** Proof that a host gate verified one exact artifact. Only the gate can create one. */
    public static final class Approval {
        private final Gate issuer;
        private final String provider;
        private final String dialect;
        private final ArtifactDigest digest;
        private final String manifest;
        private final String binding;
        private final String authorization;
        private final boolean contextLimit;
        private final boolean contextOffset;
        // Context path to the canonical text of the value approved for it.
        private final Map<String, String> contextValues;

        private Approval(Gate issuer, String provider, String dialect, ArtifactDigest digest,
                String manifest, String binding, String authorization, Map<String, String> contextValues) {
            this(issuer, provider, dialect, digest, manifest, binding, authorization, contextValues, false, false);
        }

        private Approval(Gate issuer, String provider, String dialect, ArtifactDigest digest,
                String manifest, String binding, String authorization, Map<String, String> contextValues,
                boolean contextLimit, boolean contextOffset) {
            this.contextValues = contextValues;
            this.contextLimit = contextLimit;
            this.contextOffset = contextOffset;
            this.issuer = issuer;
            this.provider = provider;
            this.dialect = dialect;
            this.digest = digest;
            this.manifest = manifest;
            this.binding = binding;
            this.authorization = authorization;
        }

        public String provider() { return provider; }
        public String dialect() { return dialect; }
        public String artifactDigest() { return digest.artifact(); }
        public String parametersDigest() { return digest.parameters(); }
        public String manifestFingerprint() { return manifest; }
        public String bindingFingerprint() { return binding; }
        public String authorizationFingerprint() { return authorization; }
        public String verifierVersion() { return VERIFIER_VERSION; }
    }

    /** The canonical text of one value, for inspectors to use in "value" operands. */
    public static String encodeValue(Object value) {
        return ExecutionManifest.encodeValue(value);
    }

    /** Built by the host. A dispatcher asks the same gate whether an approval still covers its artifact. */
    public static final class Gate {
        private final Map<String, Registration> providers = new HashMap<>();

        public Gate(List<Registration> registrations) {
            for (var r : registrations) {
                if (r.inspector() instanceof IProviderPlanCompiler)
                    throw new IllegalStateException("Provider '" + r.provider()
                            + "' registers a compiler as its inspector; it would approve itself.");
                if (providers.putIfAbsent(r.provider(), r) != null)
                    throw new IllegalStateException("Provider '" + r.provider() + "' is registered twice.");
            }
        }

        /** For an artifact that binds no value from the context except its page; otherwise it is refused. */
        public Approval approve(String provider, ExecutionManifest manifest, Object artifact) {
            return approve(provider, manifest, artifact, null);
        }

        /**
         * {@code context} supplies the values the artifact binds from the context, such as the tenant. The approval
         * covers those values only. The host must take them from a source it trusts.
         */
        public Approval approve(
                String provider, ExecutionManifest manifest, Object artifact, ExecutionContext context) {
            Objects.requireNonNull(manifest, "manifest");
            Objects.requireNonNull(artifact, "artifact");
            var r = registration(provider);
            ArtifactDigest digest;
            Inspection inspection;
            try {
                digest = r.inspector().digest(artifact);
                inspection = r.inspector().inspect(artifact);
                if (!r.inspector().digest(artifact).equals(digest))
                    throw reject("access.artifact.changed", "The artifact changed while inspected.");
            } catch (RejectedException e) {
                throw e;
            } catch (RuntimeException e) {
                throw reject("access.unprovable", "The inspector failed.");
            }
            if (inspection.description() == null)
                throw reject("access.unprovable", inspection.reason() == null ? "no-reason" : inspection.reason());

            verify(manifest, r, inspection.description());
            var values = captureContext(context, contextPaths(manifest, r, inspection.description()));
            return new Approval(this, provider, r.inspector().dialect(), digest, manifest.fingerprint(),
                    r.binding().fingerprint(), manifest.authorizationFingerprint(), values,
                    fromContext(inspection.description().limit()), fromContext(inspection.description().offset()));
        }

        private static boolean fromContext(Operand operand) {
            return operand != null && operand.kind().equals("context");
        }

        /** Approves one exact artifact for an authorized write. */
        public Approval approveWrite(String provider, MutationConformance.Manifest manifest, Object artifact) {
            return approveWrite(provider, manifest, artifact, null);
        }

        public Approval approveWrite(String provider, MutationConformance.Manifest manifest, Object artifact,
                ExecutionContext context) {
            Objects.requireNonNull(manifest, "manifest");
            Objects.requireNonNull(artifact, "artifact");
            var r = registration(provider);
            if (!(r.inspector() instanceof MutationConformance.WriteInspector inspector))
                throw reject("access.inspector.missing", "No write inspector for '" + provider + "'.");
            ArtifactDigest digest;
            MutationConformance.Inspection inspection;
            try {
                digest = inspector.digest(artifact);
                inspection = inspector.inspectWrite(artifact);
                if (!inspector.digest(artifact).equals(digest))
                    throw reject("access.artifact.changed", "The artifact changed while inspected.");
            } catch (RejectedException e) {
                throw e;
            } catch (RuntimeException e) {
                throw reject("access.unprovable", "The inspector failed.");
            }
            if (inspection.description() == null)
                throw reject("access.unprovable", inspection.reason() == null ? "no-reason" : inspection.reason());

            MutationConformance.verify(manifest, r, inspection.description());
            var values = captureContext(
                    context, MutationConformance.contextPaths(manifest, r, inspection.description()));
            return new Approval(this, provider, inspector.dialect(), digest, manifest.fingerprint(),
                    r.binding().fingerprint(), manifest.authorizationFingerprint(), values);
        }

        /** For an artifact that binds nothing from the context; otherwise it is refused. */
        public ExecutionContext ensureApproved(Approval approval, ExecutionManifest manifest, Object artifact) {
            return ensureApproved(approval, manifest, artifact, null);
        }

        /**
         * Call immediately before dispatch, with the authority, artifact and context about to be used. A page size
         * or offset bound from the context is refused unless the context holds the authorized integer, and every
         * other value bound from it must be the approved one. Returns a read-only copy of the context that was
         * checked: bind parameters from that copy, not from the context passed in.
         */
        public ExecutionContext ensureApproved(
                Approval approval, ExecutionManifest manifest, Object artifact, ExecutionContext context) {
            ensureCovers(approval, manifest.fingerprint(), manifest.authorizationFingerprint(), artifact);
            var root = manifest.nodes().stream().filter(x -> x.parentId() == null).findFirst().orElseThrow();
            // Copied before it is checked, so a later change to the caller's values cannot reach the dispatch.
            var snapshot = snapshot(context);
            if (approval.contextLimit)
                ensurePage(snapshot, ExecutionContextKeys.PAGINATION_LIMIT, root.limit());
            if (approval.contextOffset)
                ensurePage(snapshot, ExecutionContextKeys.PAGINATION_OFFSET, root.offset());
            ensureContext(approval, snapshot);
            return snapshot;
        }

        private static ExecutionContext snapshot(ExecutionContext context) {
            return context == null
                    ? ExecutionContext.EMPTY
                    : new ExecutionContext(
                            Collections.unmodifiableMap(new LinkedHashMap<>(context.effectiveValues())),
                            context.deadlineUtc());
        }

        private static Map<String, String> captureContext(ExecutionContext context, Set<String> paths) {
            var values = new LinkedHashMap<String, String>();
            for (var path : paths) {
                Object value = context == null ? null : context.effectiveValues().get(path);
                if (value == null) throw reject("access.context.missing", "No value for '" + path + "'.");
                if (!scalar(value))
                    throw reject("access.context.unsupported", "'" + path + "' is not a scalar.");
                values.put(path, ExecutionManifest.encodeValue(value));
            }
            return values;
        }

        private static void ensureContext(Approval approval, ExecutionContext context) {
            for (var entry : approval.contextValues.entrySet()) {
                Object value = context.effectiveValues().get(entry.getKey());
                if (value == null || !scalar(value)
                        || !ExecutionManifest.encodeValue(value).equals(entry.getValue()))
                    throw reject("access.context.mismatch", "The value of '" + entry.getKey() + "' differs.");
            }
        }

        // Only values that cannot change after they were compared.
        private static boolean scalar(Object value) {
            return value instanceof Boolean || value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte || value instanceof java.math.BigDecimal
                    || value instanceof Float || value instanceof Double || value instanceof String
                    || value instanceof UUID;
        }

        // Only integers: a provider would round or parse anything else into a value nobody compared.
        private static void ensurePage(ExecutionContext context, String key, Integer authorized) {
            Object value = context == null ? null : context.effectiveValues().get(key);
            boolean integral = value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte;
            if (!integral || authorized == null || ((Number) value).longValue() != authorized.longValue())
                throw reject("access.page.mismatch", "The bound limit or offset differs.");
        }

        public ExecutionContext ensureApproved(
                Approval approval, MutationConformance.Manifest manifest, Object artifact) {
            return ensureApproved(approval, manifest, artifact, null);
        }

        /** Returns the checked, read-only copy of the context to bind parameters from. */
        public ExecutionContext ensureApproved(Approval approval, MutationConformance.Manifest manifest,
                Object artifact, ExecutionContext context) {
            ensureCovers(approval, manifest.fingerprint(), manifest.authorizationFingerprint(), artifact);
            var snapshot = snapshot(context);
            ensureContext(approval, snapshot);
            return snapshot;
        }

        private void ensureCovers(Approval approval, String manifest, String authorization, Object artifact) {
            Objects.requireNonNull(approval, "approval");
            if (approval.issuer != this)
                throw reject("access.approval.foreign", "Another gate issued this approval.");
            var r = registration(approval.provider);
            ArtifactDigest digest;
            try {
                digest = r.inspector().digest(artifact);
            } catch (RejectedException e) {
                throw e;
            } catch (RuntimeException e) {
                throw reject("access.approval.mismatch", "The artifact can no longer be read.");
            }
            if (!digest.equals(approval.digest)
                    || !manifest.equals(approval.manifest)
                    || !authorization.equals(approval.authorization)
                    || !r.binding().fingerprint().equals(approval.binding)
                    || !r.inspector().dialect().equals(approval.dialect))
                throw reject("access.approval.mismatch", "The approval does not cover this dispatch.");
        }

        private Registration registration(String provider) {
            var r = providers.get(provider);
            if (r == null) throw reject("access.inspector.missing", "No inspector for '" + provider + "'.");
            return r;
        }
    }

    static final int MAX_NODES = 64;
    static final int MAX_ITEMS = 512;
    private static final int MAX_DEPTH = 32;
    static final int MAX_PREDICATES = 1000;

    private record Column(int node, String column) {}

    /** Compares what is allowed with what the artifact will do. Anything unproven is refused. */
    private static void verify(ExecutionManifest manifest, Registration r, Description d) {
        checkCapabilities(r);

        if (manifest.nodes().size() > MAX_NODES || d.scopes().size() > MAX_NODES
                || d.objects().size() > MAX_ITEMS || d.outputs().size() > MAX_ITEMS
                || d.functions().size() > MAX_ITEMS
                || d.scopes().stream().anyMatch(x -> x.orderedBy().size() > MAX_ITEMS))
            throw reject("access.limit", "Too many nodes, objects or columns.");
        var budget = new int[] {MAX_PREDICATES};
        for (var output : d.outputs()) measure(output.aggregate(), 0, budget);
        for (var scope : d.scopes()) {
            measure(scope.predicate(), 0, budget);
            for (var order : scope.orderedBy()) measure(order.aggregate(), 0, budget);
        }

        if (!d.operation().equals("read")) throw reject("access.operation", "Only reads can be approved.");
        if (verified(r, Guarantee.FUNCTIONS) && !d.functions().isEmpty())
            throw reject("access.function.refused", "No function is declared.");
        if (d.scopes().size() != manifest.nodes().size()
                || d.scopes().stream().map(Scope::node).distinct().count() != d.scopes().size())
            throw reject("access.scope.mismatch", "Scopes do not match the authorized nodes.");

        var used = new HashSet<String>();
        var outputs = new HashSet<Column>();
        var cursorColumns = new HashSet<Column>();
        var cursorAggregates = new HashSet<String>();
        for (var node : manifest.nodes()) {
            // Refused rather than partly checked. Connections are not modelled yet.
            if (node.viaConnection() != null)
                throw reject("access.manifest.unsupported", "Connections are not supported.");

            var scope = d.scopes().stream().filter(x -> x.node() == node.id()).findFirst()
                    .orElseThrow(() -> reject("access.scope.mismatch", "Node " + node.id() + " has no scope."));
            var entity = single(r.binding().entities().stream()
                    .filter(x -> x.entity().equals(node.entityId())).toList());
            if (!Objects.equals(scope.parent(), node.parentId()))
                throw reject("access.scope.mismatch", "Node " + node.id() + " parent.");
            if (!scope.object().equals(entity.object()))
                throw reject("access.object.undeclared", "Node " + node.id() + " reads '" + scope.object() + "'.");
            used.add(entity.object());

            if (verified(r, Guarantee.JOINS)) verifyJoin(node, scope, r.binding());

            for (var field : node.fields()) outputs.add(new Column(node.id(), column(entity, field)));

            var readable = new HashSet<String>();
            node.fields().forEach(f -> readable.add(column(entity, f)));
            node.reads().stream().filter(x -> x.path().isEmpty() && x.field() != null)
                    .forEach(x -> readable.add(column(entity, x.field())));
            var sorts = verifyOrder(node, scope, entity, readable, r.binding());
            // Only a first or later page of the root builds a cursor, and only where the host allows its values out.
            if (entity.cursorOutputs() && node.parentId() == null && node.limit() != null && node.limit() > 0
                    && node.offset() == null)
                for (var sort : sorts)
                    if (sort.aggregate() == null) cursorColumns.add(new Column(node.id(), sort.column()));
                    else cursorAggregates.add(node.id() + ";" + canonical(sort.aggregate()));

            // Taken from the manifest, not from the artifact, so it also holds when conditions are delegated.
            for (var read : node.reads())
                for (var hop : read.path()) used.add(related(hop, r.binding()).entity().object());

            if (verified(r, Guarantee.PREDICATES)
                    && !canonical(expected(node, entity, r.binding())).equals(canonical(scope.predicate())))
                throw reject("access.predicate.mismatch", "Node " + node.id() + " condition differs.");
        }

        var root = single(manifest.nodes().stream().filter(x -> x.parentId() == null).toList());
        verifyPage(root.limit(), d.limit(), ExecutionContextKeys.PAGINATION_LIMIT);
        verifyPage(root.offset(), d.offset(), ExecutionContextKeys.PAGINATION_OFFSET);

        if (!used.equals(new HashSet<>(d.objects())))
            throw reject("access.object.undeclared", "The artifact touches an object outside the manifest.");

        var returned = d.outputs().stream().filter(x -> x.aggregate() == null)
                .map(x -> new Column(x.node(), x.column())).toList();
        if (d.outputs().stream().map(Output::name).distinct().count() != d.outputs().size()
                || !d.outputs().stream().allMatch(x -> x.aggregate() == null
                        ? outputs.contains(new Column(x.node(), x.column()))
                                || (x.cursor() && cursorColumns.contains(new Column(x.node(), x.column())))
                        : x.cursor() && x.column().isEmpty()
                                && cursorAggregates.contains(x.node() + ";" + canonical(x.aggregate()))))
            throw reject("access.output.unauthorized", "An output is not an authorized field.");
        if (!returned.containsAll(outputs))
            throw reject("access.output.missing", "An authorized field is not returned.");
    }

    // Sorting and paging belong to the root. The only addition allowed is the bound key, last and ascending, on
    // a page without an offset.
    // Returns every sort the node may have, the key included.
    private static List<Order> verifyOrder(
            ExecutionManifest.Node node, Scope scope, StorageEntity entity, Set<String> readable,
            StorageBinding binding) {
        if (node.continuation()
                || node.order().stream()
                        .anyMatch(x -> x.isAggregate() ? x.effectivePath().size() != 1 : !x.isRootField())
                || (node.parentId() != null
                        && (!node.order().isEmpty() || node.limit() != null || node.offset() != null)))
            throw reject("access.manifest.unsupported", "This sorting or paging cannot be compared.");

        var expected = new ArrayList<Order>(node.order().stream()
                .map(x -> {
                    boolean descending =
                            x.direction() == com.foundgine.core.semantic.query.SemanticSortDirection.DESC;
                    return x.isAggregate()
                            ? new Order("", descending, aggregate(node, binding, x))
                            : new Order(column(entity, x.field()), descending);
                })
                .toList());
        var tieBreaker = node.limit() != null && node.limit() > 0 && node.offset() == null && entity.key() != null
                        && expected.stream().noneMatch(x -> x.column().equals(entity.key()))
                ? new Order(entity.key(), false)
                : null;

        if (scope.orderedBy().stream().anyMatch(
                x -> x.aggregate() == null && !readable.contains(x.column()) && !x.equals(tieBreaker)))
            throw reject("access.order.unauthorized", "Node " + node.id() + " orders by another column.");
        var actual = scope.orderedBy().stream().map(AccessConformance::canonical).toList();
        boolean exact = actual.equals(expected.stream().map(AccessConformance::canonical).toList());
        if (tieBreaker != null) expected.add(tieBreaker);
        if (exact || actual.equals(expected.stream().map(AccessConformance::canonical).toList())) return expected;
        throw reject("access.order.mismatch", "Node " + node.id() + " is sorted differently.");
    }

    private static Operand aggregate(ExecutionManifest.Node node, StorageBinding binding, SemanticOrderTerm term) {
        var related = related(term.effectivePath().get(0), binding);
        var target = related.entity();
        var rule = relatedRule(node, related.relationship().relationship());
        var subquery = new Subquery(target.object(),
                new Operand("column", node.id(), related.relationship().parentColumn()),
                related.relationship().childColumn(),
                rule == null ? null : rule(rule, -1, target, 0));
        return switch (term.aggregate()) {
            case COUNT -> new Operand("count", 0, "", subquery);
            case MIN -> new Operand("min", 0, column(target, term.field()), subquery);
            case MAX -> new Operand("max", 0, column(target, term.field()), subquery);
            default -> throw unsupported();
        };
    }

    private record Related(StorageRelationship relationship, StorageEntity entity) {}

    private static Related related(RelationshipId id, StorageBinding binding) {
        var relationship = single(binding.relationships().stream().filter(x -> x.relationship().equals(id)).toList());
        if (relationship.target() == null)
            throw reject("access.binding.incomplete", "A relationship read by a condition has no target.");
        return new Related(relationship, single(binding.entities().stream()
                .filter(x -> x.entity().equals(relationship.target())).toList()));
    }

    private static AuthorizationPredicate relatedRule(ExecutionManifest.Node node, RelationshipId relationship) {
        return single(node.relatedRules().stream().filter(x -> x.relationship().equals(relationship)).toList())
                .predicate();
    }

    // A value bound from the pagination context is compared by ensureApproved.
    private static void verifyPage(Integer authorized, Operand actual, String contextKey) {
        boolean matches = authorized == null
                ? actual == null
                : actual != null
                        && ((actual.kind().equals("context") && actual.text().equals(contextKey))
                                || (actual.kind().equals("value")
                                        && actual.text().equals(ExecutionManifest.encodeValue(authorized))));
        if (!matches) throw reject("access.page.mismatch", "The limit or offset differs.");
    }

    // Every context value the artifact says it binds. A delegated provider may not report its conditions, so the
    // paths named by the authorized row rules are added for it.
    private static Set<String> contextPaths(ExecutionManifest manifest, Registration r, Description d) {
        var paths = new TreeSet<String>();
        for (var scope : d.scopes()) {
            collect(scope.predicate(), paths);
            for (var order : scope.orderedBy()) collect(order.aggregate(), paths);
        }
        for (var output : d.outputs()) collect(output.aggregate(), paths);
        if (!verified(r, Guarantee.PREDICATES))
            for (var node : manifest.nodes()) {
                collect(node.rowRule(), paths, 0);
                for (var related : node.relatedRules()) collect(related.predicate(), paths, 0);
            }
        return paths;
    }

    static void collect(Predicate p, Set<String> paths) {
        if (p == null) return;
        collect(p.left(), paths);
        collect(p.right(), paths);
        for (var child : p.children()) collect(child, paths);
    }

    static void collect(Operand o, Set<String> paths) {
        if (o == null) return;
        if (o.kind().equals("context")) paths.add(o.text());
        if (o.subquery() != null) collect(o.subquery().predicate(), paths);
    }

    static void collect(AuthorizationPredicate p, Set<String> paths, int depth) {
        if (p == null) return;
        if (depth > MAX_DEPTH) throw reject("access.limit", "The row rule is too deep.");
        if (p.kind() == AuthorizationPredicateKind.MEMBER_ACCESS && p.left() != null
                && p.left().kind() == AuthorizationPredicateKind.CONTEXT_PARAMETER)
            paths.add(p.left().name() + "." + p.name());
        collect(p.left(), paths, depth + 1);
        collect(p.right(), paths, depth + 1);
    }

    static void checkCapabilities(Registration r) {
        for (var g : Guarantee.values()) {
            var level = r.capabilities().getOrDefault(g, Level.UNSUPPORTED);
            if (level == Level.VERIFIED) continue;
            // Only what happens inside a remote system can be delegated; what is touched and returned cannot.
            if (level != Level.DELEGATED || g == Guarantee.OBJECTS || g == Guarantee.PROJECTION)
                throw reject("access.capability.unsupported", g.name());
            if (!r.acceptedDelegations().contains(g)) throw reject("access.capability.delegated", g.name());
        }
    }

    static boolean verified(Registration r, Guarantee g) {
        return r.capabilities().get(g) == Level.VERIFIED;
    }

    static String column(StorageEntity entity, FieldId field) {
        return single(entity.columns().stream().filter(x -> x.field().equals(field)).toList()).column();
    }

    private static void verifyJoin(ExecutionManifest.Node node, Scope scope, StorageBinding binding) {
        var relationship = node.viaRelationship() == null ? null
                : single(binding.relationships().stream()
                        .filter(x -> x.relationship().equals(node.viaRelationship())).toList());
        if ((relationship == null) != (node.parentId() == null))
            throw reject("access.join.mismatch", "Node " + node.id() + " has no relationship.");
        var join = relationship == null ? Join.ROOT : relationship.optional() ? Join.LEFT_OUTER : Join.INNER;
        if (scope.join() != join
                || !Objects.equals(scope.parentColumn(), relationship == null ? null : relationship.parentColumn())
                || !Objects.equals(scope.childColumn(), relationship == null ? null : relationship.childColumn()))
            throw reject("access.join.mismatch", "Node " + node.id() + " is joined differently.");
    }

    private static Predicate expected(ExecutionManifest.Node node, StorageEntity entity, StorageBinding binding) {
        var parts = new ArrayList<Predicate>();
        if (node.rowRule() != null) parts.add(rule(node.rowRule(), node.id(), entity, 0));
        if (node.filter() != null) parts.add(filter(node.filter(), node, node.id(), entity, binding, 0, 0));
        return all(parts);
    }

    private static Predicate all(List<Predicate> parts) {
        if (parts.isEmpty()) return null;
        return parts.size() == 1 ? parts.get(0) : group("and", parts);
    }

    static Predicate group(String kind, List<Predicate> children) {
        return new Predicate(kind, children, null, null);
    }

    static Predicate rule(AuthorizationPredicate p, int node, StorageEntity entity, int depth) {
        if (p == null) throw unsupported();
        if (depth > MAX_DEPTH) throw reject("access.limit", "The row rule is too deep.");
        return switch (p.kind()) {
            case AND -> group("and", List.of(
                    rule(p.left(), node, entity, depth + 1), rule(p.right(), node, entity, depth + 1)));
            case OR -> group("or", List.of(
                    rule(p.left(), node, entity, depth + 1), rule(p.right(), node, entity, depth + 1)));
            case NOT -> group("not", List.of(rule(p.left(), node, entity, depth + 1)));
            case EQUAL, NOT_EQUAL -> new Predicate(
                    p.kind() == AuthorizationPredicateKind.EQUAL ? "eq" : "neq", List.of(),
                    operand(p.left(), node, entity), operand(p.right(), node, entity));
            default -> throw unsupported();
        };
    }

    private static Operand operand(AuthorizationPredicate p, int node, StorageEntity entity) {
        if (p != null && p.kind() == AuthorizationPredicateKind.CONSTANT)
            return new Operand("value", 0, ExecutionManifest.encodeValue(p.value()));
        if (p == null || p.kind() != AuthorizationPredicateKind.MEMBER_ACCESS || p.left() == null)
            throw unsupported();
        return switch (p.left().kind()) {
            case CONTEXT_PARAMETER -> new Operand("context", 0, p.left().name() + "." + p.name());
            case RESOURCE_PARAMETER, PARAMETER -> new Operand("column", node,
                    single(entity.columns().stream().filter(x -> x.member().equals(p.name())).toList()).column());
            default -> throw unsupported();
        };
    }

    // For mutations, which do not model related rows: a condition that reads them is refused.
    static Predicate filter(SemanticFilterExpression f, int alias, StorageEntity entity, int depth) {
        return filter(f, null, alias, entity, null, 0, depth);
    }

    // alias is the node id, or -level inside a subquery.
    private static Predicate filter(SemanticFilterExpression f, ExecutionManifest.Node node, int alias,
            StorageEntity entity, StorageBinding binding, int level, int depth) {
        if (depth > MAX_DEPTH) throw reject("access.limit", "The filter is too deep.");
        if (f instanceof SemanticAndFilter and)
            return group("and", and.expressions().stream()
                    .map(x -> filter(x, node, alias, entity, binding, level, depth + 1)).toList());
        if (f instanceof SemanticOrFilter or)
            return group("or", or.expressions().stream()
                    .map(x -> filter(x, node, alias, entity, binding, level, depth + 1)).toList());
        if (f instanceof SemanticFieldFilter x)
            return new Predicate(x.operator().name().toLowerCase(Locale.ROOT), List.of(),
                    new Operand("column", alias, column(entity, x.field())),
                    new Operand("value", 0, ExecutionManifest.encodeValue(x.value())));
        if (f instanceof SemanticRelationshipFilter x) {
            boolean every = x.quantifier() == SemanticRelationshipQuantifier.ALL;
            var subquery = rows(x.relationship(), x.predicate(), every, node, alias, binding, level, depth);
            var exists = new Predicate("exists", List.of(), new Operand("rows", 0, "", subquery), null);
            return x.quantifier() == SemanticRelationshipQuantifier.SOME ? exists : group("not", List.of(exists));
        }
        if (f instanceof SemanticAggregateFilter x) {
            var subquery = rows(x.relationship(), x.predicate(), false, node, alias, binding, level, depth);
            Operand left;
            Object value = x.value();
            if (x.aggregate() == SemanticFilterAggregate.COUNT) {
                Long count = AggregateExecutionStrategyResolver.tryGetIntegral(value);
                if (count == null) throw unsupported();
                value = count;
                left = new Operand("count", 0, "", subquery);
            } else {
                if (x.field() == null) throw unsupported();
                var target = related(x.relationship(), binding).entity();
                left = new Operand(x.aggregate() == SemanticFilterAggregate.MIN ? "min" : "max", 0,
                        column(target, x.field()), subquery);
            }
            return new Predicate(x.operator().name().toLowerCase(Locale.ROOT), List.of(), left,
                    new Operand("value", 0, ExecutionManifest.encodeValue(value)));
        }
        throw unsupported();
    }

    // The rows behind one relationship, with its row rule and then the condition on them.
    private static Subquery rows(RelationshipId id, SemanticFilterExpression predicate, boolean negate,
            ExecutionManifest.Node node, int alias, StorageBinding binding, int level, int depth) {
        if (node == null || binding == null) throw unsupported();
        var related = related(id, binding);
        var parts = new ArrayList<Predicate>();
        var rule = relatedRule(node, id);
        if (rule != null) parts.add(rule(rule, -(level + 1), related.entity(), 0));
        if (predicate != null) {
            var inner = filter(predicate, node, -(level + 1), related.entity(), binding, level + 1, depth + 1);
            parts.add(negate ? group("not", List.of(inner)) : inner);
        }
        return new Subquery(related.entity().object(),
                new Operand("column", alias, related.relationship().parentColumn()),
                related.relationship().childColumn(), all(parts));
    }

    static void measure(Predicate p, int depth, int[] budget) {
        if (p == null) return;
        if (depth > MAX_DEPTH || --budget[0] < 0) throw reject("access.limit", "A condition is too large.");
        for (var child : p.children()) measure(child, depth + 1, budget);
        measure(p.left(), depth, budget);
        measure(p.right(), depth, budget);
    }

    static void measure(Operand o, int depth, int[] budget) {
        if (o == null || o.subquery() == null) return;
        if (depth > MAX_DEPTH || --budget[0] < 0) throw reject("access.limit", "A condition is too large.");
        measure(o.subquery().outer(), depth + 1, budget);
        measure(o.subquery().predicate(), depth + 1, budget);
    }

    // Only reordering and flattening of AND and OR are treated as equal.
    static String canonical(Predicate p) {
        if (p == null) return "-";
        p = existence(p);
        var b = new StringBuilder();
        text(b, p.kind());
        if (p.kind().equals("and") || p.kind().equals("or")) {
            if (p.left() != null || p.right() != null || p.children().isEmpty()) throw unsupported();
            var parts = new ArrayList<String>();
            flatten(p, p.kind(), parts);
            Collections.sort(parts);
            parts.forEach(part -> text(b, part));
        } else {
            for (var child : p.children()) text(b, canonical(child));
            text(b, canonical(p.left()));
            text(b, canonical(p.right()));
        }
        return b.toString();
    }

    private static String canonical(Operand o) {
        if (o == null) return "-";
        var b = new StringBuilder();
        text(b, o.kind());
        b.append(o.node()).append(';');
        text(b, o.text());
        var q = o.subquery();
        if (q != null) {
            text(b, q.object());
            text(b, canonical(q.outer()));
            text(b, q.column());
            text(b, canonical(q.predicate()));
        }
        return b.toString();
    }

    private static String canonical(Order o) {
        var b = new StringBuilder();
        text(b, o.column());
        b.append(o.descending() ? '1' : '0');
        text(b, canonical(o.aggregate()));
        return b.toString();
    }

    // Some comparisons with a count only ask whether there is a row, and a provider may write them that way.
    private static Predicate existence(Predicate p) {
        var left = p.left();
        var right = p.right();
        if (left == null || right == null || left.subquery() == null || !left.kind().equals("count")
                || !right.kind().equals("value") || !p.children().isEmpty())
            return p;
        Boolean found = switch (p.kind() + right.text()) {
            case "gt|i:0", "gte|i:1", "neq|i:0" -> true;
            case "eq|i:0", "lt|i:1", "lte|i:0" -> false;
            default -> null;
        };
        if (found == null) return p;
        var exists = new Predicate("exists", List.of(),
                new Operand("rows", left.node(), left.text(), left.subquery()), null);
        return found ? exists : group("not", List.of(exists));
    }

    private static void flatten(Predicate p, String kind, List<String> parts) {
        for (var child : p.children())
            if (child.kind().equals(kind) && !child.children().isEmpty()) flatten(child, kind, parts);
            else parts.add(canonical(child));
    }

    static <T> T single(List<T> matches) {
        if (matches.size() != 1)
            throw reject("access.binding.incomplete", "The storage binding is missing or ambiguous.");
        return matches.get(0);
    }

    static RejectedException unsupported() {
        return reject("access.manifest.unsupported", "A condition cannot be compared.");
    }

    static RejectedException reject(String code, String detail) {
        return new RejectedException(code, detail);
    }

    // Length-prefixed, so adjacent values cannot run into each other.
    static void text(StringBuilder b, String value) {
        b.append(value.length()).append(':').append(value);
    }

    static String digest(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }
}
