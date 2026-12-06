package com.foundgine.core.semantic.configuration;

/**
 * Entity map for a type that is both the semantic model and the persistence type: every value-like property maps to
 * the member of the same name on the same type, so there is no model-to-storage mapping layer when the domain class
 * is also the storage class. Shorthand for {@code map.convention()}; see
 * {@link FoundgineEntityMapBuilder#convention}.
 *
 * <pre>{@code model.identityMap(Customer.class);}</pre>
 *
 * <p>Java cannot read the type argument of a generic class instantiated without a subclass, so the type is passed
 * explicitly: {@code new FoundgineIdentityEntityMap<>(Customer.class)}.
 */
public final class FoundgineIdentityEntityMap<T> extends FoundgineEntityMap<T, T> {
    public FoundgineIdentityEntityMap(Class<T> type) {
        super(type, type);
    }

    @Override
    public void configure(FoundgineEntityMapBuilder<T, T> map) {
        map.convention();
    }
}
