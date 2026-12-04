package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.PropertyRef;
import com.foundgine.core.semantic.configuration.PropertyReflection;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.FieldSelection;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Field-level selection for one role on one entity. The starting state is {@link #includeAll()}. Calls apply in order.
 * It restricts both reading and writing of scalar fields; relationships are declared separately, and a selection never
 * grants an operation by itself.
 *
 * <pre>{@code
 * role.fields(Customer.class, f -> f.excludeAll().include(Customer::id, Customer::name))
 * }</pre>
 */
public final class FoundgineFieldSelectionBuilder<TEntity> {
    private FieldSelection selection;

    FoundgineFieldSelectionBuilder(FieldSelection current) {
        selection = current == null ? FieldSelection.ALL : current;
    }

    FieldSelection selection() { return selection; }

    /** Includes every field (the default) and discards earlier include/exclude calls. */
    public FoundgineFieldSelectionBuilder<TEntity> includeAll() {
        selection = FieldSelection.ALL;
        return this;
    }

    /** Excludes every field. Follow with {@link #include} to build an allow-list. */
    public FoundgineFieldSelectionBuilder<TEntity> excludeAll() {
        selection = FieldSelection.NONE;
        return this;
    }

    /**
     * Includes the given fields, after {@link #excludeAll()} or {@link #exclude}.
     *
     * @throws IllegalStateException every field is already included, so the call would not restrict anything
     */
    @SafeVarargs
    public final FoundgineFieldSelectionBuilder<TEntity> include(PropertyRef<TEntity, ?>... fields) {
        selection = selection.include(names(fields));
        return this;
    }

    /** Excludes the given fields. */
    @SafeVarargs
    public final FoundgineFieldSelectionBuilder<TEntity> exclude(PropertyRef<TEntity, ?>... fields) {
        selection = selection.exclude(names(fields));
        return this;
    }

    private static String[] names(PropertyRef<?, ?>[] fields) {
        Objects.requireNonNull(fields, "fields");
        if (fields.length == 0) throw new IllegalArgumentException("Name at least one field.");
        List<String> names = new ArrayList<>();
        for (PropertyRef<?, ?> field : fields)
            names.add(AuthorizationMemberNames.semantic(PropertyReflection.resolve(field).name()));
        return names.toArray(String[]::new);
    }
}
