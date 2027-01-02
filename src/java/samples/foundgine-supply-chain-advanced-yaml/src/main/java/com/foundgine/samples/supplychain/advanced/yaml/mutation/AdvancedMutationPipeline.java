package com.foundgine.samples.supplychain.advanced.yaml.mutation;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.mutation.*;
import com.foundgine.core.semantic.SemanticEntity;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.SemanticModelBuilder;
import com.foundgine.core.semantic.mutation.*;
import com.foundgine.core.semantic.security.SecurityInvariantIds;
import com.foundgine.core.semantic.security.warrants.CapabilityGrant;
import com.foundgine.runtime.capabilities.SemanticCapabilityContractDiscovery;
import com.foundgine.runtime.*;
import com.foundgine.runtime.controlplane.auditlog.IAuditLog;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;

import java.util.*;
import java.util.concurrent.CompletionStage;

/**
 * End-to-end Advanced sample mutation boundary: Intent -> semantic planning -> authorization ->
 * execution IR -> provider -> domain mutation. The provider is deliberately an application adapter;
 * the runtime remains provider-neutral.
 */
public final class AdvancedMutationPipeline implements IFoundgineMutations {
    public static final EntityId PLACE_ORDER = EntityId.create("PlaceOrderCommand");
    public static final EntityId CANCEL_ORDER = EntityId.create("CancelOrderCommand");

    private final SupplyChainData data;
    private final Authorization.Context auth;
    private final FoundgineMutationEngine engine;
    private final MutationWarrantAuthority warrants;
    private final List<CapabilityGrant> grants;

    public AdvancedMutationPipeline(SupplyChainData data, Authorization.Context auth) {
        this(data, auth, new DomainMutationProvider(data, auth));
    }

    public AdvancedMutationPipeline(
            SupplyChainData data,
            Authorization.Context auth,
            IMutationBatchExecutionProvider provider) {
        this(data, auth, provider, new InMemoryAuditLog());
    }

    public AdvancedMutationPipeline(SupplyChainData data, Authorization.Context auth, IAuditLog auditLog) {
        this(data, auth, new DomainMutationProvider(data, auth), auditLog);
    }

    public AdvancedMutationPipeline(
            SupplyChainData data,
            Authorization.Context auth,
            IMutationBatchExecutionProvider provider,
            IAuditLog auditLog) {
        this(data, auth, provider, auditLog, null);
    }

    /** With a warrant authority, the engine verifies who executes and refuses the approver. */
    public AdvancedMutationPipeline(
            SupplyChainData data, Authorization.Context auth, IAuditLog auditLog, MutationWarrantAuthority warrants) {
        this(data, auth, new DomainMutationProvider(data, auth), auditLog, Objects.requireNonNull(warrants));
    }

    private AdvancedMutationPipeline(
            SupplyChainData data,
            Authorization.Context auth,
            IMutationBatchExecutionProvider provider,
            IAuditLog auditLog,
            MutationWarrantAuthority warrants) {
        this.data = Objects.requireNonNull(data);
        this.auth = Objects.requireNonNull(auth);
        var model = mutationModel();
        var schema = schema(model);
        var policy =
                SupplyChainAuthorization.create(auth, Map.of());
        this.warrants = warrants;
        this.grants = SemanticCapabilityContractDiscovery.describe(model, policy).capabilities().stream()
                .map(c -> new CapabilityGrant(c.id(), c.operation(), List.of()))
                .toList();
        this.engine =
                new FoundgineMutationEngine(
                        schema,
                        policy,
                        Objects.requireNonNull(provider),
                        model,
                        warrants == null ? null : warrants.resolver(),
                        warrants == null ? null : MutationWarrantAuthority.ISSUER,
                        warrants == null ? null : warrants.replays,
                        null,
                        warrants == null ? null : warrants.revocations,
                        null,
                        Objects.requireNonNull(auditLog, "auditLog"));
    }

    /** The same mutation, stating who is calling now. */
    public SemanticMutationRequest asCaller(SemanticMutationRequest request, String subject, String tenant) {
        if (warrants == null) throw new IllegalStateException("No warrant authority is configured.");
        return new SemanticMutationRequest(request.graph(), warrants.contextFor(subject, tenant, grants));
    }

    /** Refuses direct execution: every mutation must be approved and then executed as approved. */
    public AdvancedMutationPipeline requireApproval(boolean value) {
        engine.requireApproval(value);
        return this;
    }

    public SemanticMutationRequest createPlaceOrderRequest(
            String actor, int customerId, int productId, int quantity, String idempotencyKey) {
        var op = new SemanticMutationOperation(
                PLACE_ORDER,
                SemanticMutationKind.CREATE,
                List.of(
                        value(PLACE_ORDER, "Actor", actor),
                        value(PLACE_ORDER, "CustomerId", customerId),
                        value(PLACE_ORDER, "ProductId", productId),
                        value(PLACE_ORDER, "Quantity", quantity),
                        value(PLACE_ORDER, "IdempotencyKey", idempotencyKey)),
                null, List.of(), List.of(field(PLACE_ORDER, "OrderId")), List.of(), List.of());
        return new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(op)));
    }

    public SemanticMutationRequest createCancelOrderRequest(
            String actor, int orderId, String idempotencyKey) {
        var op = new SemanticMutationOperation(
                CANCEL_ORDER,
                SemanticMutationKind.CREATE,
                List.of(
                        value(CANCEL_ORDER, "Actor", actor),
                        value(CANCEL_ORDER, "OrderId", orderId),
                        value(CANCEL_ORDER, "IdempotencyKey", idempotencyKey)),
                null, List.of(), List.of(field(CANCEL_ORDER, "OrderId")), List.of(), List.of());
        return new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(op)));
    }

    public CompletionStage<MutationExecutionResult> placeOrder(
            String actor, int customerId, int productId, int quantity, String idempotencyKey) {
        return executeAsync(createPlaceOrderRequest(actor, customerId, productId, quantity, idempotencyKey));
    }

    public CompletionStage<MutationExecutionResult> cancelOrder(
            String actor, int orderId, String idempotencyKey) {
        return executeAsync(createCancelOrderRequest(actor, orderId, idempotencyKey));
    }

    @Override
    public MutationDryRunResult dryRun(SemanticMutationRequest request) {
        return engine.dryRun(request);
    }

    @Override
    public MutationDryRunResult dryRun(SemanticMutationRequest request, String correlationId) {
        return engine.dryRun(request, correlationId);
    }

    @Override
    public CompletionStage<MutationExecutionResult> executeAsync(
            SemanticMutationRequest request, ExecutionContext context, CancellationToken cancellationToken) {
        return engine.executeAsync(request, context, cancellationToken);
    }

    @Override
    public MutationPlanApproval approve(SemanticMutationRequest request, String approvedBy) {
        return engine.approve(request, approvedBy);
    }

    @Override
    public MutationPlanApproval approve(SemanticMutationRequest request, String approvedBy, String correlationId) {
        return engine.approve(request, approvedBy, correlationId);
    }

    @Override
    public CompletionStage<MutationExecutionResult> executeApprovedAsync(
            MutationPlanApproval approval, ExecutionContext context, CancellationToken cancellationToken) {
        return engine.executeApprovedAsync(approval, context, cancellationToken);
    }

    private static SemanticMutationField value(EntityId entity, String name, Object value) {
        return new SemanticMutationField(field(entity, name), value);
    }

    private static FieldId field(EntityId entity, String name) {
        return FieldId.create(
                entity == PLACE_ORDER ? "PlaceOrderCommand" : "CancelOrderCommand", name);
    }

    private static FieldId field(EntityId entity, String name, boolean ignored) {
        return field(entity, name);
    }

    /**
     * Command capabilities are semantic entities, but they are not part of the generated
     * supply-chain/domain topology. Keep their command-only contract local to the mutation boundary.
     *
     * <p>Keep this model local to the mutation boundary so the command contract cannot contaminate
     * the application semantic model.
     */
    private static SemanticModel mutationModel() {
        var builder = new SemanticModelBuilder();

        builder.entity(
                PLACE_ORDER,
                "PlaceOrderCommand",
                e -> {
                    e.identity(FieldId.create("PlaceOrderCommand", "OrderId"), "OrderId");
                    e.field(
                            FieldId.create("PlaceOrderCommand", "Actor"),
                            "Actor",
                            String.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("PlaceOrderCommand", "CustomerId"),
                            "CustomerId",
                            int.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("PlaceOrderCommand", "ProductId"),
                            "ProductId",
                            int.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("PlaceOrderCommand", "Quantity"),
                            "Quantity",
                            int.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("PlaceOrderCommand", "IdempotencyKey"),
                            "IdempotencyKey",
                            String.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("PlaceOrderCommand", "OrderId"),
                            "OrderId",
                            int.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.aliases("PlaceOrder");
                });

        builder.entity(
                CANCEL_ORDER,
                "CancelOrderCommand",
                e -> {
                    e.identity(FieldId.create("CancelOrderCommand", "OrderId"), "OrderId");
                    e.field(
                            FieldId.create("CancelOrderCommand", "Actor"),
                            "Actor",
                            String.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("CancelOrderCommand", "OrderId"),
                            "OrderId",
                            int.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.field(
                            FieldId.create("CancelOrderCommand", "IdempotencyKey"),
                            "IdempotencyKey",
                            String.class,
                            null,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.aliases("CancelOrder");
                });

        return builder.build().freeze();
    }

    private static MutationSchema schema(SemanticModel model) {
        return new MutationSchema() {
            @Override
            public MutationEntitySchema getEntity(EntityId id) {
                SemanticEntity e = model.get(id);
                var fields = new LinkedHashMap<FieldId, ColumnId>();
                var columns = new LinkedHashSet<ColumnId>();
                for (var f : e.fields()) {
                    var c = ColumnId.create(e.name(), f.name());
                    fields.put(f.id(), c);
                    columns.add(c);
                }
                FieldId identity = e.identity().fieldId();
                return new MutationEntitySchema(
                        id,
                        e.name(),
                        columns,
                        fields,
                        identity == null ? null : fields.get(identity));
            }

            @Override
            public MutationRelationshipSchema getRelationship(RelationshipId id) {
                throw new UnsupportedOperationException(
                        "Command mutations do not use relationship filters.");
            }
        };
    }

    private static final class DomainMutationProvider
            implements IMutationBatchExecutionProvider, IMutationSecurityConformanceEvaluator {
        private final SupplyChainData data;
        private final Authorization.Context auth;

        DomainMutationProvider(SupplyChainData data, Authorization.Context auth) {
            this.data = data;
            this.auth = auth;
        }

        @Override
        public MutationSecurityConformanceResult evaluate(ExecutionMutationIR ir) {
            // This provider passes already-typed values directly into the domain
            // mutation services; it never interpolates or reparses executable text.
            // Therefore parameterized-values is a concrete property of this exact
            // execution path. Atomicity/idempotency remain domain-service concerns
            // and are not claimed unless required by this IR.
            return new MutationSecurityConformanceResult(
                    getClass().getName(),
                    List.of(SecurityInvariantIds.PARAMETERIZED_VALUES),
                    List.of());
        }

        @Override
        public MutationBatchResult executeBatch(ExecutionMutationIR ir, ExecutionContext context) {
            var results = new ArrayList<MutationResult>();
            for (var op : ir.operations()) {
                if (op.kind() != com.foundgine.core.semantic.planning.mutation.MutationKind.CREATE)
                    throw new IllegalArgumentException(
                            "Advanced command provider only accepts CREATE command operations.");
                var values = values(op);
                String name = op.entity().name();
                if ("PlaceOrderCommand".equals(name)) {
                    var service = new PlaceOrderService(data);
                    var r =
                            service.placeOrder(
                                    (String) values.get("Actor"),
                                    auth,
                                    number(values, "CustomerId"),
                                    List.of(
                                            new PlaceOrderService.OrderLine(
                                                    number(values, "ProductId"),
                                                    number(values, "Quantity"))),
                                    (String) values.get("IdempotencyKey"));
                    results.add(
                            new MutationResult(
                                    1, Map.of(field(PLACE_ORDER, "OrderId"), r.orderId())));
                } else if ("CancelOrderCommand".equals(name)) {
                    var service = new CancelOrderService(data);
                    var r =
                            service.cancelOrder(
                                    (String) values.get("Actor"),
                                    auth,
                                    number(values, "OrderId"),
                                    (String) values.get("IdempotencyKey"));
                    results.add(
                            new MutationResult(
                                    1, Map.of(field(CANCEL_ORDER, "OrderId"), r.orderId())));
                } else
                    throw new IllegalArgumentException(
                            "Unknown Advanced mutation command: " + name);
            }
            return new MutationBatchResult(results);
        }

        private static Map<String, Object> values(
                com.foundgine.core.semantic.planning.mutation.MutationOperation op) {
            var out = new LinkedHashMap<String, Object>();
            for (var f : op.fields()) {
                if (f.source() != null)
                    throw new UnsupportedOperationException(
                            "Command provider does not support field correlation yet.");
                out.put(fieldName(op.entity(), f.column()), f.value());
            }
            return out;
        }

        private static String fieldName(MutationEntitySchema entity, ColumnId column) {
            return entity.fields().entrySet().stream()
                    .filter(e -> e.getValue().equals(column))
                    .map(e -> knownFieldName(entity.name(), e.getKey()))
                    .findFirst()
                    .orElseThrow();
        }

        private static String knownFieldName(String entity, FieldId id) {
            for (String name :
                    List.of(
                            "Actor",
                            "CustomerId",
                            "ProductId",
                            "Quantity",
                            "IdempotencyKey",
                            "OrderId")) if (FieldId.create(entity, name).equals(id)) return name;
            throw new IllegalArgumentException("Unknown command field " + id.value());
        }

        private static int number(Map<String, Object> values, String key) {
            return ((Number) values.get(key)).intValue();
        }
    }
}
