using Foundgine.Core.Semantic.Configuration;

namespace Foundgine.Runtime.Authorization;

/// <summary>Adds the fluent authorization layer to the structural <see cref="FoundgineModel"/> declared in Core.</summary>
public static class FoundgineAuthorizationModelExtensions
{
    /// <summary>Declares role, row-level and trusted-claim authorization for the whole semantic model.</summary>
    public static FoundgineModelBuilder Authorization<TActor>(
        this FoundgineModelBuilder model, Action<FoundgineAuthorizationBuilder<TActor>> configure)
    {
        ArgumentNullException.ThrowIfNull(model);
        ArgumentNullException.ThrowIfNull(configure);
        var definition = model.Context.Feature<AuthorizationDefinition>();
        if (definition is not null && definition.ActorType != typeof(TActor))
            throw new InvalidOperationException($"Authorization actor type '{definition.ActorType.Name}' cannot be changed to '{typeof(TActor).Name}' by an overlay.");
        if (definition is null)
        {
            definition = new AuthorizationDefinition(typeof(TActor));
            model.Context.SetFeature(definition);
        }

        configure(new FoundgineAuthorizationBuilder<TActor>(definition));
        return model;
    }

    /// <summary>Compiles the model's fluent authorization declarations into a provider-independent runtime authorization model.</summary>
    public static FoundgineAuthorizationModel BuildAuthorization(this FoundgineModel model)
    {
        ArgumentNullException.ThrowIfNull(model);
        return FoundgineAuthorizationModel.Compile(model.Collect());
    }
}
