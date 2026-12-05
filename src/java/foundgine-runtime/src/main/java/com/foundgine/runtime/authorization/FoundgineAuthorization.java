package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.FoundgineConfigurationContext;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import java.util.Objects;

/**
 * Adds the fluent authorization layer to the structural {@link FoundgineModel} declared in Core. Java has no
 * extension methods, so these are static: {@code FoundgineAuthorization.authorization(model, User.class)} is
 * C#'s {@code model.Authorization<User>(...)} and {@code FoundgineAuthorization.buildAuthorization(new MyModel())}
 * is C#'s {@code new MyModel().BuildAuthorization()}.
 */
public final class FoundgineAuthorization {
    private FoundgineAuthorization() {}

    /** Declares role, row-level and trusted-claim authorization for the whole semantic model. */
    public static <TActor> FoundgineAuthorizationBuilder<TActor> authorization(
            FoundgineModelRegistrar model, Class<TActor> actorType) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(actorType, "actorType");
        FoundgineConfigurationContext context = model.context();
        AuthorizationDefinition definition = context.feature(AuthorizationDefinition.class);
        if (definition != null && definition.actorType != actorType)
            throw new IllegalStateException("An authorization overlay cannot change the actor type from "
                    + definition.actorType.getSimpleName() + " to " + actorType.getSimpleName() + ".");
        if (definition == null) {
            definition = new AuthorizationDefinition(actorType);
            context.setFeature(AuthorizationDefinition.class, definition);
            context.addValidator(() -> FoundgineAuthorizationModel.compile(context));
        }
        return new FoundgineAuthorizationBuilder<>(definition);
    }

    /** Compiles the model's fluent authorization declarations into a provider-independent authorization model. */
    public static FoundgineAuthorizationModel buildAuthorization(FoundgineModel model) {
        Objects.requireNonNull(model, "model");
        return FoundgineAuthorizationModel.compile(model.collect());
    }
}
