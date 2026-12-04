using System.Security.Claims;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security.Execution;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Foundgine.Runtime.Authorization;

/// <summary>The validated caller handed to the security context lambda. Roles are limited to declared roles.</summary>
public sealed record FoundgineCaller(string Subject, string Tenant, IReadOnlyList<string> Roles, ClaimsPrincipal Principal);

/// <summary>Host wiring for a declared authorization model. Everything host specific is supplied as a lambda.</summary>
public sealed class FoundgineAuthorizationRegistrationBuilder
{
    internal FoundgineAuthorizationRegistrationBuilder(FoundgineAuthorizationModel model) => Model = model;

    internal FoundgineAuthorizationModel Model { get; private set; }
    internal Func<IServiceProvider, ClaimsPrincipal?>? PrincipalAccessor { get; private set; }
    internal Func<IServiceProvider, FoundgineCaller, SecurityExecutionContext?>? ContextFactory { get; private set; }
    internal string SubjectClaimName { get; private set; } = "sub";
    internal string TenantClaimName { get; private set; } = "tenant_id";
    internal string RoleClaimName { get; private set; } = "role";

    /// <summary>Required. Returns the principal the host has already authenticated for the current request.</summary>
    public FoundgineAuthorizationRegistrationBuilder Principal(Func<IServiceProvider, ClaimsPrincipal?> accessor)
    {
        PrincipalAccessor = accessor ?? throw new ArgumentNullException(nameof(accessor));
        return this;
    }

    /// <summary>
    /// Registers the <see cref="ISecurityExecutionContextProvider"/> from a lambda, typically a warrant issuer call.
    /// It runs on every request for an authenticated caller with a subject, a tenant and at least one declared role.
    /// </summary>
    public FoundgineAuthorizationRegistrationBuilder SecurityContext(Func<IServiceProvider, FoundgineCaller, SecurityExecutionContext?> factory)
    {
        ContextFactory = factory ?? throw new ArgumentNullException(nameof(factory));
        return this;
    }

    /// <summary>Overrides the claim names. Defaults: <c>sub</c>, <c>tenant_id</c>, <c>role</c>.</summary>
    public FoundgineAuthorizationRegistrationBuilder IdentityClaims(string subject = "sub", string tenant = "tenant_id", string role = "role")
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(subject);
        ArgumentException.ThrowIfNullOrWhiteSpace(tenant);
        ArgumentException.ThrowIfNullOrWhiteSpace(role);
        (SubjectClaimName, TenantClaimName, RoleClaimName) = (subject, tenant, role);
        return this;
    }

    /// <summary>Applies a fluent overlay over the declared roles before registration.</summary>
    public FoundgineAuthorizationRegistrationBuilder Overlay<TActor>(Action<FoundgineAuthorizationOverlayBuilder<TActor>> configure)
    {
        Model = Model.WithOverlay(configure);
        return this;
    }
}

/// <summary>Marks that the authorization policy comes from <c>AddFoundgineAuthorization</c>.</summary>
internal sealed class FoundgineAuthorizationRegistrationMarker;

internal sealed class DeclaredSecurityContextProvider(
    IServiceProvider services, FoundgineAuthorizationRegistrationBuilder registration) : ISecurityExecutionContextProvider
{
    public SecurityExecutionContext? GetSecurityExecutionContext()
    {
        var user = registration.PrincipalAccessor!(services);
        if (user?.Identity?.IsAuthenticated != true) return null;
        var subject = user.FindFirst(registration.SubjectClaimName)?.Value;
        var tenant = user.FindFirst(registration.TenantClaimName)?.Value;
        if (string.IsNullOrWhiteSpace(subject) || string.IsNullOrWhiteSpace(tenant)) return null;
        var roles = user.FindAll(registration.RoleClaimName).Select(c => c.Value)
            .Where(role => registration.Model.Roles.Contains(role, StringComparer.Ordinal))
            .Distinct(StringComparer.Ordinal).ToArray();
        return roles.Length == 0 ? null : registration.ContextFactory!(services, new FoundgineCaller(subject, tenant, roles, user));
    }
}

public static class FoundgineAuthorizationServiceCollectionExtensions
{
    /// <summary>
    /// Registers a declared authorization model: the model itself (its roles and claims), the policy used by
    /// <c>AddFoundgine</c> and, when <see cref="FoundgineAuthorizationRegistrationBuilder.SecurityContext"/> is set,
    /// the security context provider. Call this before <c>AddFoundgine</c> and before warrant registration.
    /// </summary>
    /// <returns>The registered model, with overlays applied.</returns>
    public static FoundgineAuthorizationModel AddFoundgineAuthorization(
        this IServiceCollection services, FoundgineAuthorizationModel model,
        Action<FoundgineAuthorizationRegistrationBuilder> configure)
    {
        ArgumentNullException.ThrowIfNull(services);
        ArgumentNullException.ThrowIfNull(model);
        ArgumentNullException.ThrowIfNull(configure);
        if (services.Any(d => d.ServiceType == typeof(FoundgineAuthorizationModel)))
            throw new InvalidOperationException("A Foundgine authorization model is already registered. Compose extra rules with Overlay(...).");

        var registration = new FoundgineAuthorizationRegistrationBuilder(model);
        configure(registration);
        if (registration.PrincipalAccessor is null)
            throw new InvalidOperationException("AddFoundgineAuthorization requires Principal(...).");

        var registered = registration.Model;
        services.AddSingleton(registered);
        services.AddSingleton(new FoundgineAuthorizationRegistrationMarker());
        services.Replace(ServiceDescriptor.Singleton<ISemanticAuthorizationPolicy>(
            provider => registered.CreatePolicy(() => registration.PrincipalAccessor(provider))));
        if (registration.ContextFactory is not null)
            services.Replace(ServiceDescriptor.Singleton<ISecurityExecutionContextProvider>(
                provider => new DeclaredSecurityContextProvider(provider, registration)));
        return registered;
    }
}
