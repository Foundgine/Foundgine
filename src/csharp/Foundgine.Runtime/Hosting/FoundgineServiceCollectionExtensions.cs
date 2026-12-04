using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security.Warrants;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Foundgine.Runtime.Authorization;

namespace Foundgine.Runtime;

/// <summary>
/// Dependency-injection registration for the application-facing Foundgine API.
/// Provider adapters register IProviderPlanCompiler and IExecutionProvider; this registration
/// supplies the shared semantic authorizer and planner required by provider readers.
/// </summary>
public static class FoundgineServiceCollectionExtensions
{
    /// <summary>
    /// Registers Foundgine with the supplied semantic model and the default allow-all policy.
    /// Applications that require authorization should use the overload that supplies an explicit policy.
    /// </summary>
    public static IServiceCollection AddFoundgine(
        this IServiceCollection services,
        SemanticModel model)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(model);

        return services.AddFoundgine(options =>
        {
            options.Model = model;
            options.AuthorizationPolicy = new AllowAllSemanticAuthorizationPolicy();
        });
    }

    public static IServiceCollection AddFoundgine(
        this IServiceCollection services,
        SemanticModel model,
        ISemanticAuthorizationPolicy authorizationPolicy)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(model);
        ArgumentNullException.ThrowIfNull(authorizationPolicy);

        return services.AddFoundgine(options =>
        {
            options.Model = model;
            options.AuthorizationPolicy = authorizationPolicy;
        });
    }

    public static IServiceCollection AddFoundgine(
        this IServiceCollection services,
        Action<FoundgineOptions> configure)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(configure);

        var options = new FoundgineOptions();
        configure(options);
        options.ApplyCapabilities(services);

        if (options.Model is null && options.Metadata is not null)
        {
            var builder = options.Metadata.FromMetadata();
            options.SemanticConfiguration?.Invoke(builder);
            options.Model = builder.Build();
        }

        if (options.Model is null)
            throw new InvalidOperationException(
                "Foundgine requires a SemanticModel or structural metadata via UseMetadata().");

        // Cross the construction/trust boundary once during application startup.
        // Runtime consumers receive the immutable snapshot rather than the
        // builder/lifecycle representation.
        var contract = options.Model.Freeze().CreateSnapshot();

        if (options.AuthorizationPolicy is null && options.AuthorizationConfiguration is not null)
        {
            options.AuthorizationPolicy = new ConfiguredSemanticAuthorizationPolicy(
                options.AuthorizationConfiguration,
                options.AuthorizationContext);
        }

        // AddFoundgineAuthorization registers a policy that needs the built provider, so it is resolved lazily below.
        var declared = options.AuthorizationPolicy is null &&
                       services.Any(d => d.ServiceType == typeof(Foundgine.Runtime.Authorization.FoundgineAuthorizationRegistrationMarker));

        if (options.AuthorizationPolicy is null && !declared)
            throw new InvalidOperationException(
                "Foundgine requires an ISemanticAuthorizationPolicy or configured authorization.");

        services.AddSingleton(options);
        services.AddSingleton(contract);
        // Provider integrations such as EF Core consume these same semantic services.
        // Register them centrally so hosts do not need to compose duplicate instances.
        if (!declared)
            services.Replace(ServiceDescriptor.Singleton<ISemanticAuthorizationPolicy>(options.AuthorizationPolicy!));
        services.TryAddSingleton<SemanticAuthorizer>();
        services.TryAddSingleton<ISemanticAuthorizer>(sp => sp.GetRequiredService<SemanticAuthorizer>());
        services.TryAddSingleton<Foundgine.Core.Semantic.Planning.Planner>();
        services.AddSingleton<ISemanticContractProvider>(new SemanticContractProvider(contract));
        services.AddSingleton<FoundgineEngine>(serviceProvider =>
        {
            // Security services are registered by host integrations (Keycloak, etc.) and
            // resolved here, at the trust boundary, rather than captured in transport input.
            options.WarrantKeyResolver ??= serviceProvider.GetService<ISecurityWarrantKeyResolver>();
            options.WarrantReplayStore ??= serviceProvider.GetService<ISecurityWarrantReplayStore>();
            options.WarrantRevocationStore ??= serviceProvider.GetService<ISecurityWarrantRevocationStore>();
            options.WarrantDelegationTrustResolver ??= serviceProvider.GetService<ISecurityWarrantDelegationTrustResolver>();
            options.AuthorizationPolicy ??= serviceProvider.GetRequiredService<ISemanticAuthorizationPolicy>();
            return new FoundgineEngine(
                serviceProvider.GetRequiredService<FoundgineOptions>(),
                serviceProvider.GetRequiredService<SemanticContractSnapshot>(),
                serviceProvider.GetRequiredService<IProviderPlanCompiler>(),
                serviceProvider.GetRequiredService<IExecutionProvider>());
        });
        services.AddSingleton<IFoundgine>(serviceProvider =>
            serviceProvider.GetRequiredService<FoundgineEngine>());
        services.AddSingleton<IFoundgineExecutor>(serviceProvider =>
            serviceProvider.GetRequiredService<FoundgineEngine>());
        services.AddSingleton<IFoundgineResultHandles>(serviceProvider =>
            serviceProvider.GetRequiredService<FoundgineEngine>());

        if (options.MutationSchema is not null &&
            (options.MutationProvider is not null || options.MutationProviderFactory is not null))
            services.AddSingleton<IFoundgineMutations>(serviceProvider =>
            {
                options.WarrantKeyResolver ??= serviceProvider.GetService<ISecurityWarrantKeyResolver>();
                options.WarrantReplayStore ??= serviceProvider.GetService<ISecurityWarrantReplayStore>();
                options.WarrantRevocationStore ??= serviceProvider.GetService<ISecurityWarrantRevocationStore>();
                options.WarrantDelegationTrustResolver ??= serviceProvider.GetService<ISecurityWarrantDelegationTrustResolver>();
                options.AuthorizationPolicy ??= serviceProvider.GetRequiredService<ISemanticAuthorizationPolicy>();
                var mutationProvider = options.MutationProvider ??
                    options.MutationProviderFactory!(serviceProvider);
                return new FoundgineMutationEngine(
                    options.MutationSchema,
                    options.AuthorizationPolicy!,
                    mutationProvider,
                    options.Model,
                    options.WarrantKeyResolver,
                    options.ExpectedWarrantIssuer,
                    options.WarrantReplayStore,
                    options.SecurityResourceLimits,
                    options.WarrantRevocationStore,
                    options.WarrantDelegationTrustResolver,
                    serviceProvider.GetService<Foundgine.Runtime.ControlPlane.AuditLog.IAuditLog>(),
                    options.MutationLedger ??
                        serviceProvider.GetService<Foundgine.Runtime.Recovery.IMutationExecutionLedger>(),
                    options.MutationReconciler ??
                        serviceProvider.GetService<Foundgine.Core.Execution.Mutation.IMutationReconciler>(),
                    options.MutationLeaseDuration,
                    options.ResultCache);
            });

        return services;
    }
}
