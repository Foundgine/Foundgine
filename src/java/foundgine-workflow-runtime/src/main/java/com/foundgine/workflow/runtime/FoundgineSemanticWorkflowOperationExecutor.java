package com.foundgine.workflow.runtime;

import com.foundgine.core.execution.CancellationToken;
import com.foundgine.core.execution.ExecutionCellKey;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.execution.ExecutionResult;
import com.foundgine.core.execution.ExecutionRow;
import com.foundgine.core.semantic.ModelVersionLabel;
import com.foundgine.core.semantic.SemanticEntity;
import com.foundgine.core.semantic.SemanticField;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.intent.ReadAndFilter;
import com.foundgine.core.semantic.intent.ReadFieldFilter;
import com.foundgine.core.semantic.intent.ReadFilter;
import com.foundgine.core.semantic.intent.ReadIntent;
import com.foundgine.core.semantic.intent.ReadOrder;
import com.foundgine.core.semantic.intent.ReadSelection;
import com.foundgine.core.semantic.query.SemanticFilterOperator;
import com.foundgine.core.semantic.query.SemanticSortDirection;
import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.runtime.IFoundgineExecutor;
import com.foundgine.workflow.CompiledSemanticWorkflow;
import com.foundgine.workflow.ExecutionGraph;
import com.foundgine.workflow.StitchingException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Java implementation of {@code Foundgine.Workflow.Runtime.FoundgineSemanticWorkflowOperationExecutor}.
 *
 * <p>Executes one compiled YAML workflow step through the real Foundgine semantic execution pipeline. The step becomes
 * a provider-neutral {@link ReadIntent}: its root is the step's semantic entity, its selections are the public
 * {@code select} fields plus the compiler-generated hidden {@code joinFields}, input bindings become equality filters
 * and relationship parent keys become an {@code IN} filter on the child join property. The intent is executed by
 * {@link IFoundgineExecutor#executeAsync(ReadIntent, ExecutionContext, CancellationToken)}, so semantic name
 * resolution, authorization, planning, model-version isolation and the configured provider adapter all apply. Nothing
 * here issues SQL or bypasses authorization.
 *
 * <p>Result rows are mapped back by semantic identity (cell entity and field ids), never by provider column names, and
 * keyed by the names the compiled step declared.
 *
 * <p>Static checks run first and fail closed before the security reference is resolved: the step must be
 * {@code read/query}, its integration, adapter and provider must match a host binding, its {@code @label} release must
 * be one this worker serves, and its entity and every selected field must exist in that semantic model.
 */
public final class FoundgineSemanticWorkflowOperationExecutor implements CompiledSemanticWorkflow.OperationExecutor {

    /**
     * Declares that a compiler-selected integration is served by this worker's Foundgine runtime. The compiled step's
     * integration, adapter and provider must all match; anything else fails closed, so a stale or foreign workflow
     * catalogue can never route a step to an integration the host did not configure.
     */
    public record IntegrationBinding(String integration, String adapter, String provider) {
        public IntegrationBinding {
            if (blank(integration) || blank(adapter) || blank(provider))
                throw new IllegalArgumentException("Workflow integration bindings require an integration, adapter and provider.");
        }
    }

    /**
     * Trusted execution scope minted by the host from the opaque security-context reference: the warrant-backed
     * security context (may be {@code null} for hosts that authorize through {@code SemanticAuthorizationContext}) and
     * the execution context values (tenant, claim scopes, deadline) consumed by row filters and provider conformance.
     */
    public record ExecutionScope(SecurityExecutionContext security, ExecutionContext context) {}

    /**
     * Resolves the opaque reference carried through Temporal into the trusted scope. A missing, expired, revoked or
     * mismatched reference must throw; returning {@code null} is also treated as a denial.
     */
    @FunctionalInterface
    public interface SecurityContextResolver {
        ExecutionScope resolve(String securityContextReference, String workflow, CompiledSemanticWorkflow.Step step);
    }

    /** An execution engine and the frozen semantic model it was built from, held for one step. */
    public static final class EngineLease implements AutoCloseable {
        private final IFoundgineExecutor executor;
        private final SemanticModel model;
        private final AtomicReference<Runnable> release;

        public EngineLease(IFoundgineExecutor executor, SemanticModel model, Runnable release) {
            this.executor = Objects.requireNonNull(executor, "executor");
            this.model = Objects.requireNonNull(model, "model");
            this.release = new AtomicReference<>(release);
        }

        public IFoundgineExecutor executor() { return executor; }
        public SemanticModel model() { return model; }

        /** Releases the underlying runtime lease once; later calls do nothing. */
        @Override public void close() {
            var action = release.getAndSet(null);
            if (action != null) action.run();
        }
    }

    /** Resolves the engine for a model release label (the {@code @v1} suffix of a compiled step's model). */
    @FunctionalInterface
    public interface EngineResolver {
        EngineLease acquire(String modelLabel);
    }

    /** A compiled step output: the name the step declared and the semantic field it resolved to. */
    record Output(String name, SemanticField field) {}

    private final Map<String, IntegrationBinding> bindings;
    private final EngineResolver engines;
    private final SecurityContextResolver security;

    public FoundgineSemanticWorkflowOperationExecutor(Collection<IntegrationBinding> bindings, EngineResolver engines,
                                                     SecurityContextResolver security) {
        Objects.requireNonNull(bindings, "bindings");
        this.engines = Objects.requireNonNull(engines, "engines");
        this.security = Objects.requireNonNull(security, "security");
        var map = new LinkedHashMap<String, IntegrationBinding>();
        for (var binding : bindings) {
            Objects.requireNonNull(binding, "binding");
            if (map.putIfAbsent(binding.integration(), binding) != null)
                throw new IllegalArgumentException("Workflow integration '" + binding.integration() + "' is bound more than once.");
        }
        if (map.isEmpty()) throw new IllegalArgumentException("At least one workflow integration binding is required.");
        this.bindings = Map.copyOf(map);
    }

    @Override
    public List<Map<String, Object>> execute(CompiledSemanticWorkflow.OperationCall call) {
        Objects.requireNonNull(call, "call");
        var step = call.step();
        if (!"read".equals(step.operation()) || !"query".equals(step.capability()))
            throw new StitchingException("Workflow '" + call.workflow() + "' step '" + step.id() + "' uses '" + step.operation() + "/"
                    + step.capability() + "', which has no Foundgine runtime binding (only read/query).");
        var binding = bindings.get(step.integration());
        if (binding == null || !binding.adapter().equals(step.adapter()) || !binding.provider().equals(step.provider()))
            throw new StitchingException("Workflow '" + call.workflow() + "' step '" + step.id() + "' targets integration '"
                    + step.integration() + "' (" + step.adapter() + "/" + step.provider() + "), which this worker does not bind.");
        if (blank(call.securityContextReference()))
            throw new SecurityException("Workflow '" + call.workflow() + "' step '" + step.id() + "' has no security-context reference.");
        var model = splitModel(call.workflow(), step);

        // Static checks first (release, entity, fields): a step this worker cannot serve fails before trust is resolved.
        try (var lease = engines.acquire(model.label())) {
            var entity = resolveEntity(lease.model(), model.typeName(), call.workflow(), step);
            var outputs = outputFields(entity, step, call.workflow());

            // Trust is resolved before any plan is built or provider work happens.
            var scope = security.resolve(call.securityContextReference(), call.workflow(), step);
            if (scope == null)
                throw new SecurityException("Security-context reference for workflow '" + call.workflow() + "' step '"
                        + step.id() + "' did not resolve.");
            var intent = buildIntent(entity, outputs, call, scope.security());
            if (intent == null) return List.of();

            ExecutionResult result;
            try {
                result = lease.executor()
                        .executeAsync(intent, scope.context() == null ? ExecutionContext.EMPTY : scope.context(), CancellationToken.NONE)
                        .toCompletableFuture().join();
            } catch (CompletionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                throw failure;
            }
            if (result == null)
                throw new StitchingException("Workflow '" + call.workflow() + "' step '" + step.id() + "' returned no result.");
            var rows = new ArrayList<Map<String, Object>>(result.rows().size());
            for (var row : result.rows()) rows.add(mapRow(row, entity, outputs, call.workflow(), step));
            return rows;
        }
    }

    /** Builds the ReadIntent for a step; {@code null} when a relationship step has no parent keys (nothing to read). */
    static ReadIntent buildIntent(SemanticEntity entity, List<Output> outputs, CompiledSemanticWorkflow.OperationCall call,
                                  SecurityExecutionContext securityContext) {
        var step = call.step();
        var filters = new ArrayList<ReadFilter>();
        for (var entry : new TreeMap<>(call.filters() == null ? Map.<String, Object>of() : call.filters()).entrySet()) {
            if (entry.getValue() == null)
                throw new StitchingException("Workflow '" + call.workflow() + "' step '" + step.id() + "' binds a null value to '" + entry.getKey() + "'.");
            filters.add(new ReadFieldFilter(field(entity, entry.getKey(), call.workflow(), step).name(), SemanticFilterOperator.EQ, entry.getValue()));
        }
        var via = step.via();
        if (via != null) {
            var parentKeys = call.parentKeys() == null ? List.<Object>of() : call.parentKeys();
            if (parentKeys.isEmpty()) return null;
            if (parentKeys.size() > ExecutionGraph.MAX_IN)
                throw new StitchingException("Workflow '" + call.workflow() + "' relationship '" + via.name() + "' exceeds " + ExecutionGraph.MAX_IN + " parent keys.");
            if (parentKeys.stream().anyMatch(Objects::isNull))
                throw new StitchingException("Workflow '" + call.workflow() + "' relationship '" + via.name() + "' received a null parent key.");
            filters.add(new ReadFieldFilter(field(entity, via.childProperty(), call.workflow(), step).name(),
                    SemanticFilterOperator.IN, List.copyOf(parentKeys)));
        }
        ReadFilter filter = switch (filters.size()) {
            case 0 -> null;
            case 1 -> filters.get(0);
            default -> new ReadAndFilter(filters);
        };
        var selected = new LinkedHashSet<String>();
        for (var output : outputs) selected.add(output.field().name());
        return new ReadIntent(
                entity.name(),
                selected.stream().map(ReadSelection::new).toList(),
                filter,
                // Deterministic order keeps step results (and the Evidence built from them) stable across executions.
                List.of(new ReadOrder(entity.identity().name(), SemanticSortDirection.ASC)),
                // One more than the generic limit: an oversized result fails in the executor instead of being silently truncated.
                ExecutionGraph.MAX_TAKE + 1,
                null,
                null,
                securityContext);
    }

    static List<Output> outputFields(SemanticEntity entity, CompiledSemanticWorkflow.Step step, String workflow) {
        var names = new LinkedHashSet<String>(step.select());
        names.addAll(step.joinFields());
        if (names.size() > ExecutionGraph.MAX_SELECT + ExecutionGraph.MAX_WHERE)
            throw new StitchingException("Workflow '" + workflow + "' step '" + step.id() + "' selects too many fields.");
        var outputs = new ArrayList<Output>(names.size());
        for (var name : names) outputs.add(new Output(name, field(entity, name, workflow, step)));
        return List.copyOf(outputs);
    }

    static Map<String, Object> mapRow(ExecutionRow row, SemanticEntity entity, List<Output> outputs, String workflow,
                                      CompiledSemanticWorkflow.Step step) {
        // LinkedHashMap: nullable fields legitimately map to null, and the declared order is kept.
        var mapped = new LinkedHashMap<String, Object>();
        var cells = row.effectiveCells();
        for (var output : outputs) {
            // Root-only plans have one node per entity; take the lowest node id if a provider reports more.
            ExecutionCellKey found = null;
            for (var key : cells.keySet())
                if (key.entityId().equals(entity.id()) && key.fieldId().equals(output.field().id())
                        && (found == null || key.nodeId() < found.nodeId()))
                    found = key;
            if (found == null)
                throw new StitchingException("Workflow '" + workflow + "' step '" + step.id() + "': the provider returned no value for '"
                        + entity.name() + "." + output.field().name() + "'.");
            mapped.put(output.name(), cells.get(found));
        }
        return mapped;
    }

    record ModelReference(String typeName, String label) {}

    static ModelReference splitModel(String workflow, CompiledSemanticWorkflow.Step step) {
        var reference = step.model() == null ? "" : step.model();
        var at = reference.lastIndexOf('@');
        var typeName = at > 0 ? reference.substring(0, at) : "";
        var label = at > 0 ? ModelVersionLabel.tryNormalize(reference.substring(at + 1)) : null;
        if (typeName.isEmpty() || label == null)
            throw new StitchingException("Workflow '" + workflow + "' step '" + step.id() + "' has an invalid model reference '" + step.model() + "'.");
        return new ModelReference(typeName, label);
    }

    /**
     * Matches the compiled model to a semantic entity: the model class name first, then the simple type name against
     * entity names (never aliases, which are caller vocabulary rather than contract identity).
     */
    static SemanticEntity resolveEntity(SemanticModel model, String typeName, String workflow, CompiledSemanticWorkflow.Step step) {
        var byType = new ArrayList<SemanticEntity>();
        var byName = new ArrayList<SemanticEntity>();
        var simple = typeName.substring(typeName.lastIndexOf('.') + 1);
        for (var entity : model.entities()) {
            var type = entity.modelType();
            if (type != null && (typeName.equals(type.getName()) || typeName.equals(type.getCanonicalName()))) byType.add(entity);
            if (simple.equals(entity.name())) byName.add(entity);
        }
        if (byType.size() == 1) return byType.get(0);
        if (byType.isEmpty() && byName.size() == 1) return byName.get(0);
        throw new StitchingException(byType.size() + byName.size() == 0
                ? "Workflow '" + workflow + "' step '" + step.id() + "': model '" + typeName + "' is not in semantic model '"
                        + model.versionLabel().orElse("") + "'."
                : "Workflow '" + workflow + "' step '" + step.id() + "': model '" + typeName + "' matches more than one semantic entity.");
    }

    private static SemanticField field(SemanticEntity entity, String name, String workflow, CompiledSemanticWorkflow.Step step) {
        // The identity is declared separately from the other fields (SemanticFieldIdentity), as ReadIntentCompiler treats it.
        var fields = new ArrayList<>(entity.fields());
        var identity = entity.identity();
        if (identity != null && fields.stream().noneMatch(x -> x.id().equals(identity.fieldId())))
            fields.add(new SemanticField(identity.fieldId(), identity.name(), Object.class));
        var exact = fields.stream().filter(x -> x.name().equals(name)).toList();
        if (exact.size() == 1) return exact.get(0);
        var folded = fields.stream().filter(x -> x.name().equalsIgnoreCase(name)).toList();
        if (exact.isEmpty() && folded.size() == 1) return folded.get(0);
        throw new StitchingException("Workflow '" + workflow + "' step '" + step.id() + "': field '" + name
                + "' does not resolve to exactly one field of '" + entity.name() + "'.");
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
