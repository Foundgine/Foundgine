using Foundgine.Runtime;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Foundgine.Providers.Tools.Http;

/// <summary>Adds before and after intent logic to a domain API.</summary>
public static class FoundgineIntentHookRegistration
{
    private sealed class Marker;

    /// <summary>
    /// Wraps the registered <see cref="IFoundgineIntentHandler"/> and <see cref="IFoundgineMutationDispatcher"/>, so every
    /// transport that resolves them (HTTP, GraphQL, MCP) runs <typeparamref name="THooks"/>. Call this <b>after</b>
    /// registering them. Each wrapper keeps its service's lifetime, so hooks with scoped dependencies need a scoped
    /// handler and dispatcher. A disposable service registered through a factory is no longer disposed by the
    /// container, so register disposable handlers by type.
    /// </summary>
    public static IServiceCollection AddFoundgineIntentHooks<THooks>(this IServiceCollection services)
        where THooks : FoundgineIntentBoundaryHooks
    {
        ArgumentNullException.ThrowIfNull(services);
        if (services.Any(d => d.ServiceType == typeof(Marker)))
            throw new InvalidOperationException("Foundgine intent hooks are already registered.");

        services.TryAddTransient<THooks>();
        var handler = Decorate<IFoundgineIntentHandler>(services,
            (provider, inner) => new FoundgineHookedIntentHandler(inner, provider.GetRequiredService<THooks>()));
        var dispatcher = Decorate<IFoundgineMutationDispatcher>(services,
            (provider, inner) => new FoundgineHookedMutationDispatcher(inner, provider.GetRequiredService<THooks>()));
        if (!handler && !dispatcher)
            throw new InvalidOperationException(
                "Register IFoundgineIntentHandler or IFoundgineMutationDispatcher before adding intent hooks.");

        services.AddSingleton<Marker>();
        return services;
    }

    private static bool Decorate<TService>(
        IServiceCollection services, Func<IServiceProvider, TService, TService> wrap) where TService : class
    {
        var found = false;
        for (var i = 0; i < services.Count; i++)
        {
            var descriptor = services[i];
            if (descriptor.ServiceType != typeof(TService) || descriptor.IsKeyedService) continue;
            // Registering the concrete type keeps the container responsible for disposing it.
            if (descriptor.ImplementationType is { } type)
                services.TryAdd(ServiceDescriptor.Describe(type, type, descriptor.Lifetime));
            services[i] = ServiceDescriptor.Describe(typeof(TService),
                provider => wrap(provider, (TService)Create(provider, descriptor)), descriptor.Lifetime);
            found = true;
        }

        return found;
    }

    private static object Create(IServiceProvider provider, ServiceDescriptor descriptor) =>
        descriptor.ImplementationInstance
        ?? descriptor.ImplementationFactory?.Invoke(provider)
        ?? provider.GetRequiredService(descriptor.ImplementationType!);
}
