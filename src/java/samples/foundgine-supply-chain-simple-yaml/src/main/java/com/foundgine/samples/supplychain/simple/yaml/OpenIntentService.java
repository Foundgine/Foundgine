package com.foundgine.samples.supplychain.simple.yaml;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.IExecutionProvider;
import com.foundgine.core.execution.IProviderPlanCompiler;
import com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider;
import com.foundgine.core.semantic.SemanticEntity;
import com.foundgine.core.semantic.SemanticField;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.intent.ReadIntentCompiler;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import com.foundgine.core.semantic.mutation.SemanticMutationIntentBuilder;
import com.foundgine.core.semantic.query.SemanticFilterOperator;
import com.foundgine.core.serialization.JsonReadIntentAdapter;
import com.foundgine.runtime.FoundgineMutationEngine;
import com.foundgine.runtime.FoundgineOptions;
import com.foundgine.runtime.FoundgineServiceCollectionExtensions;
import com.foundgine.runtime.FoundgineServiceRegistry;
import com.foundgine.runtime.IFoundgine;
import com.foundgine.runtime.SemanticMutationRequest;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import com.foundgine.samples.supplychain.simple.yaml.generated.BusinessCatalog;
import com.foundgine.samples.supplychain.simple.yaml.generated.SupplyChainModel;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One door for every question and every change. There is no code per entity: a caller describes what it
 * wants in business words and Foundgine checks the words, checks the permissions, plans and executes.
 */
public final class OpenIntentService {
    private static final String TENANT_FIELD = "TenantId";
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    /** Who is calling. Built by the host from its sign-in, never read from a request. */
    public record Caller(String subject, String tenant, String role, boolean readOnly) {
        public Caller(String subject, String tenant, String role) { this(subject, tenant, role, false); }
    }

    /** A write provider for one request, plus whatever must be closed with it (a connection). */
    public record WriteSession(IMutationBatchExecutionProvider provider, AutoCloseable lease) implements AutoCloseable {
        @Override public void close() {
            if (lease == null) return;
            try { lease.close(); } catch (Exception e) { throw new IllegalStateException(e); }
        }
    }

    private final MetadataRegistry metadata;
    private final SemanticModel model;
    private final FoundgineAuthorizationModel authorization;
    private final IProviderPlanCompiler compiler;
    private final IExecutionProvider provider;
    private final Supplier<WriteSession> writes;
    private final Map<Caller, IFoundgine> readers = new ConcurrentHashMap<>();

    // One order change at a time, so an order cannot be cancelled between the check and the write.
    // This covers one running instance. Several instances need a database transaction or constraint.
    private final ReentrantLock orderChanges = new ReentrantLock();

    public OpenIntentService(IProviderPlanCompiler compiler, IExecutionProvider provider,
            Supplier<WriteSession> writes, MetadataRegistry metadata) {
        this.metadata = metadata;
        this.model = SemanticModelDiscovery.fromMetadata(metadata).build();
        this.authorization = FoundgineAuthorization.buildAuthorization(new SupplyChainModel());
        this.compiler = compiler;
        this.provider = provider;
        this.writes = writes;
    }

    public static MetadataRegistry buildMetadata() { return new SupplyChainModel().build(); }

    // ---------------------------------------------------------------- questions

    public List<Map<String, Object>> read(Caller caller, String intentJson) {
        var request = new ReadIntentCompiler(model).compile(new JsonReadIntentAdapter().parse(intentJson));
        var result = reader(caller)
                .executeAsync(request, authorization.createExecutionContext(identity(caller)), CancellationToken.NONE)
                .toCompletableFuture().join();
        var rows = new ArrayList<Map<String, Object>>();
        for (var row : result.rows()) {
            var shaped = new LinkedHashMap<String, Object>();
            row.effectiveCells().entrySet().stream()
                    .sorted(Comparator.comparingInt(cell -> cell.getKey().nodeId()))
                    .forEach(cell -> {
                        var entity = model.get(cell.getKey().entityId());
                        var field = entity.fields().stream()
                                .filter(f -> f.id().equals(cell.getKey().fieldId())).findFirst().orElseThrow();
                        shaped.put(entity.name() + "." + field.name(), cell.getValue());
                    });
            rows.add(shaped);
        }
        return rows;
    }

    // ---------------------------------------------------------------- changes

    /**
     * {@code {"entity":"Order","kind":"create","set":{..}}}, an {@code update} with {@code set} and {@code where},
     * a {@code delete} with {@code where}, or the named action {@code {"action":"cancelOrder","orderId":1}}.
     * Returns the number of rows changed.
     */
    public int write(Caller caller, String intentJson) {
        JsonNode root;
        try { root = JSON.readTree(intentJson); }
        catch (JsonProcessingException e) { throw new InvalidIntentException("The request is not valid JSON."); }
        if (root == null || !root.isObject()) throw new InvalidIntentException("The request must be an object.");

        String entityName;
        String kind;
        Map<String, Object> set;
        Map<String, Object> where;
        if (root.has("action")) {
            only(root, "action", "orderId");
            if (!"cancelOrder".equals(root.path("action").asText()) || !root.path("orderId").isInt())
                throw new InvalidIntentException("The only action is cancelOrder, with a numeric orderId.");
            var change = BusinessRules.cancelOrder(root.get("orderId").intValue());
            kind = "update";
            entityName = change.entity();
            set = change.set();
            where = change.where();
        } else {
            only(root, "entity", "kind", "set", "where");
            var entity = findEntity(text(root, "entity"));
            entityName = entity.name();
            kind = text(root, "kind").toLowerCase(Locale.ROOT);
            set = values(entity, root, "set");
            where = values(entity, root, "where");
            if (!List.of("create", "update", "delete").contains(kind))
                throw new InvalidIntentException("A change is 'create', 'update' or 'delete'.");
            // The company a row belongs to comes from sign-in. A request can neither choose nor move it.
            if (set.containsKey(TENANT_FIELD))
                throw new InvalidIntentException("TenantId is set by the system, not by the request.");
            if (kind.equals("update") && set.containsKey("Id"))
                throw new InvalidIntentException("An Id cannot be changed.");
            if (kind.equals("delete") && !set.isEmpty()) throw new InvalidIntentException("A delete takes no 'set'.");
            if (kind.equals("create") && !where.isEmpty()) throw new InvalidIntentException("A create takes no 'where'.");
            BusinessRules.check(entityName, kind, set);
        }

        if (!kind.equals("create") && where.isEmpty()) throw new InvalidIntentException("A " + kind + " needs 'where'.");
        if (kind.equals("update") && set.isEmpty()) throw new InvalidIntentException("An update needs 'set'.");

        // The engine checks this too. Asking here refuses the request before anything is read.
        if (caller.readOnly()
                || !BusinessCatalog.WRITE_GRANTS.contains(caller.role() + "|" + kind + ":" + entityName))
            throw new SecurityException("Role '" + caller.role() + "' may not " + kind + " " + entityName + ".");
        checkReferences(caller, entityName, set);

        if (!entityName.equals("Order") && !entityName.equals("OrderLine"))
            return execute(caller, new Change(kind, entityName, set, where));

        orderChanges.lock();
        try {
            if (entityName.equals("OrderLine")) return writeLine(caller, kind, set, where);
            var values = new LinkedHashMap<>(set);
            var conditions = new LinkedHashMap<>(where);
            if (kind.equals("create")) values.put("Total", BigDecimal.ZERO);
            if (kind.equals("update")) conditions.put("Status", BusinessRules.PENDING); // part of the write itself
            return execute(caller, new Change(kind, entityName, values, conditions));
        } finally {
            orderChanges.unlock();
        }
    }

    /** A line changes only while its order is Pending, and the order total changes with it. */
    private int writeLine(Caller caller, String kind, Map<String, Object> set, Map<String, Object> where) {
        var values = new LinkedHashMap<>(set);
        int orderId;
        Integer lineId = null;
        if (kind.equals("create")) {
            orderId = (Integer) values.get("OrderId");
            var product = find(caller, "Product", "Id", (Integer) values.get("ProductId"), "UnitPrice");
            values.put("UnitPrice", product.get(0).get("Product.UnitPrice"));
        } else {
            if (where.size() != 1 || !where.containsKey("Id"))
                throw new InvalidIntentException("Say which order line to change by its Id only.");
            lineId = (Integer) where.get("Id");
            var found = find(caller, "OrderLine", "Id", lineId, "OrderId");
            if (found.isEmpty()) return 0;
            orderId = (Integer) found.get(0).get("OrderLine.OrderId");
        }

        var order = find(caller, "Order", "Id", orderId, "Status");
        if (order.size() != 1 || !BusinessRules.PENDING.equals(order.get(0).get("Order.Status")))
            throw new InvalidIntentException("Order lines change only while the order is Pending.");

        var total = BigDecimal.ZERO;
        var quantity = (Integer) values.get("Quantity");
        for (var line : find(caller, "OrderLine", "OrderId", orderId, "Id", "Quantity", "UnitPrice")) {
            var changing = line.get("OrderLine.Id").equals(lineId);
            if (changing && kind.equals("delete")) continue;
            var count = changing && quantity != null ? quantity : (Integer) line.get("OrderLine.Quantity");
            total = total.add(((BigDecimal) line.get("OrderLine.UnitPrice")).multiply(BigDecimal.valueOf(count)));
        }
        if (kind.equals("create"))
            total = total.add(((BigDecimal) values.get("UnitPrice")).multiply(BigDecimal.valueOf(quantity)));

        // Both changes go in one batch, so the line and the total are saved together.
        var changed = execute(caller, new Change(kind, "OrderLine", values, where),
                new Change("update", "Order", Map.of("Total", total),
                        Map.of("Id", orderId, "Status", BusinessRules.PENDING)));
        return changed > 0 ? 1 : 0;
    }

    private record Change(String kind, String entity, Map<String, Object> set, Map<String, Object> where) {}

    private int execute(Caller caller, Change... changes) {
        var builder = new SemanticMutationIntentBuilder(model);
        for (var change : changes) {
            var operation = switch (change.kind()) {
                case "create" -> builder.create(change.entity());
                case "update" -> builder.update(change.entity());
                default -> builder.delete(change.entity());
            };
            change.set().forEach(operation::set);
            if (change.kind().equals("create")) operation.set(TENANT_FIELD, caller.tenant());
            change.where().forEach((field, value) -> operation.where(field, SemanticFilterOperator.EQ, value));
        }

        var policy = authorization.createPolicy(caller.role(), claims(caller), Map.of(), Map.of(),
                caller.readOnly(), Clock.systemUTC());
        try (var session = writes.get()) {
            var engine = new FoundgineMutationEngine(new MetadataMutationSchema(metadata), policy, session.provider(), model,
                    null, null, null, null, null, null);
            return engine.executeAsync(new SemanticMutationRequest(builder.build(), null),
                            authorization.createExecutionContext(identity(caller)), CancellationToken.NONE)
                    .toCompletableFuture().join().result().totalAffectedRows();
        }
    }

    private List<Map<String, Object>> find(Caller caller, String entity, String field, int value, String... select) {
        var intent = JSON.createObjectNode().put("rootEntity", entity);
        var selections = intent.putArray("selections");
        for (var name : select) selections.addObject().put("field", name);
        intent.putObject("filter").put("kind", "field").put("field", field).put("operator", "Eq").put("value", value);
        return read(caller, intent.toString());
    }

    /** A row may only point at something its author can see, so never at another company's data. */
    private void checkReferences(Caller caller, String entity, Map<String, Object> set) {
        set.forEach((field, value) -> {
            var target = BusinessCatalog.REFERENCES.get(entity + "." + field);
            if (target == null) return;
            if (find(caller, target, "Id", (Integer) value, "Id").isEmpty())
                throw new InvalidIntentException(target + " " + value + " does not exist.");
        });
    }

    private IFoundgine reader(Caller caller) {
        return readers.computeIfAbsent(caller, c -> {
            var services = new FoundgineServiceRegistry();
            var options = new FoundgineOptions().model(model).authorizationPolicy(authorization.createPolicy(
                    c.role(), claims(c), Map.of(), Map.of(), c.readOnly(), Clock.systemUTC()));
            FoundgineServiceCollectionExtensions.addFoundgine(services, options, compiler, provider);
            return services.getRequiredService(IFoundgine.class);
        });
    }

    private static Map<String, String> claims(Caller c) {
        return Map.of("sub", c.subject(), "tenant_id", c.tenant());
    }

    private static AuthorizationIdentity identity(Caller c) {
        return new AuthorizationIdentity(true, Set.of(c.role()), claims(c));
    }

    private SemanticEntity findEntity(String name) {
        for (var entity : model.entities()) {
            if (entity.name().equalsIgnoreCase(name)
                    || entity.effectiveAliases().stream().anyMatch(a -> a.name().equalsIgnoreCase(name))) return entity;
        }
        throw new InvalidIntentException("Unknown business object '" + name + "'.");
    }

    private static Map<String, Object> values(SemanticEntity entity, JsonNode root, String property) {
        var values = new LinkedHashMap<String, Object>();
        var node = root.get(property);
        if (node == null) return values;
        if (!node.isObject()) throw new InvalidIntentException("'" + property + "' must be an object.");
        node.fields().forEachRemaining(item -> {
            SemanticField field = entity.fields().stream().filter(f -> f.name().equalsIgnoreCase(item.getKey()))
                    .findFirst().orElseThrow(() -> new InvalidIntentException(
                            "'" + entity.name() + "' has no field '" + item.getKey() + "'."));
            var json = item.getValue();
            var type = field.clrType();
            Object value = null;
            if ((type == Integer.class || type == int.class) && json.isInt()) value = json.intValue();
            else if (type == java.math.BigDecimal.class && json.isNumber()) value = json.decimalValue();
            else if (type == String.class && json.isTextual()) value = json.textValue();
            if (value == null || values.put(field.name(), value) != null)
                throw new InvalidIntentException(
                        "Invalid or repeated value for '" + entity.name() + "." + field.name() + "'.");
        });
        return values;
    }

    private static String text(JsonNode root, String name) {
        var node = root.get(name);
        if (node == null || !node.isTextual()) throw new InvalidIntentException("'" + name + "' is required.");
        return node.textValue();
    }

    private static void only(JsonNode root, String... allowed) {
        root.fieldNames().forEachRemaining(name -> {
            if (!List.of(allowed).contains(name))
                throw new InvalidIntentException("Unknown property '" + name + "'.");
        });
    }
}
