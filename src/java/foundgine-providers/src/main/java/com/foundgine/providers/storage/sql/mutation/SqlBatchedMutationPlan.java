package com.foundgine.providers.storage.sql.mutation;

import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.execution.mutation.ProviderMutationBatchPlan;
import com.foundgine.core.semantic.planning.mutation.MutationDependency;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.util.*;

/**
 * Provider-specific PostgreSQL mutation plan containing one physical SQL command for a logical
 * batch.
 */
public final class SqlBatchedMutationPlan extends ProviderMutationBatchPlan {
    public record RowKey(int groupId, int ordinal) {}

    public record GroupMeta(
            int groupId,
            boolean ordinalAddressable,
            List<Integer> operationIndexes,
            Map<FieldId, Class<?>> returnedFieldTypes) {
        public GroupMeta {
            operationIndexes = List.copyOf(operationIndexes);
            returnedFieldTypes = Map.copyOf(returnedFieldTypes);
        }
    }

    private final String commandText;
    private final List<SqlParameterBinding> parameters;
    private final List<GroupMeta> groups;
    private final List<RowKey> rowKeys;
    private final int operationCount;
    private final List<MutationDependency> dependencies;
    private final List<NewValueCheck> newValueChecks;
    private String seal;

    public SqlBatchedMutationPlan(
            String sql,
            List<SqlParameterBinding> parameters,
            List<GroupMeta> groups,
            List<RowKey> rowKeys,
            int operationCount,
            List<SqlMutationPlan> operations,
            List<MutationDependency> dependencies) {
        this(sql, parameters, groups, rowKeys, operationCount, operations, dependencies, List.of());
    }

    public SqlBatchedMutationPlan(
            String sql,
            List<SqlParameterBinding> parameters,
            List<GroupMeta> groups,
            List<RowKey> rowKeys,
            int operationCount,
            List<SqlMutationPlan> operations,
            List<MutationDependency> dependencies,
            List<NewValueCheck> newValueChecks) {
        super(new ArrayList<>(operations));
        this.commandText = Objects.requireNonNull(sql);
        this.parameters = List.copyOf(parameters);
        this.groups = List.copyOf(groups);
        this.rowKeys = List.copyOf(rowKeys);
        this.operationCount = operationCount;
        this.dependencies = List.copyOf(dependencies);
        this.newValueChecks = List.copyOf(newValueChecks);
    }

    /** Compatibility constructor for callers that do not need dependency metadata. */
    public SqlBatchedMutationPlan(
            String sql,
            List<SqlParameterBinding> parameters,
            List<GroupMeta> groups,
            List<RowKey> rowKeys,
            int operationCount,
            List<SqlMutationPlan> operations) {
        this(sql, parameters, groups, rowKeys, operationCount, operations, List.of());
    }

    /** Used by the compiler. A plan that was not sealed this way is not executed. */
    SqlBatchedMutationPlan seal() {
        seal = digest();
        return this;
    }

    /** Refuses a plan that was not compiled, or whose content changed afterwards. */
    public void ensureIntegrity() {
        MutationPlanSeal.require(seal, digest());
    }

    private String digest() {
        return MutationPlanSeal.of(
                commandText, parameters, groups, rowKeys, dependencies, newValueChecks);
    }

    public List<NewValueCheck> newValueChecks() {
        return newValueChecks;
    }

    public String commandText() {
        return commandText;
    }

    public List<SqlParameterBinding> parameters() {
        return parameters;
    }

    public List<GroupMeta> groups() {
        return groups;
    }

    public List<RowKey> rowKeys() {
        return rowKeys;
    }

    public int operationCount() {
        return operationCount;
    }

    public List<MutationDependency> dependencies() {
        return dependencies;
    }
}
