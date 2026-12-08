using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Extensions.DependencyInjection;

namespace Foundgine.Runtime.Configuration;

/// <summary>Explicit host-owned registrations required before YAML-declared services and hooks can be activated.</summary>
public sealed class FoundgineYamlHostBindings
{
    private readonly Dictionary<string, (string Kind, string Contract, string Version)> _services = new(StringComparer.Ordinal);
    private readonly Dictionary<string, Func<object?>> _serviceResolvers = new(StringComparer.Ordinal);
    private readonly Dictionary<string, (string Type, string CredentialRef)> _authentication = new(StringComparer.Ordinal);
    private readonly HashSet<(string Domain, string Id)> _endpoints = [];
    private readonly HashSet<string> _workflows = new(StringComparer.Ordinal);
    private readonly HashSet<string> _hooks = new(StringComparer.Ordinal);

    public FoundgineYamlHostBindings RegisterService(string id, string kind, string contract, string contractVersion)
    {
        AddUnique(_services, id, (Required(kind, nameof(kind)), Required(contract, nameof(contract)), Required(contractVersion, nameof(contractVersion))));
        return this;
    }

    /// <summary>Registers a host-DI resolver; the resolver is invoked only when ResolveService is called.</summary>
    public FoundgineYamlHostBindings RegisterService<T>(string id, string kind, string contract, string contractVersion, Func<T> resolver)
        where T : class
    {
        ArgumentNullException.ThrowIfNull(resolver);
        RegisterService(id, kind, contract, contractVersion);
        _serviceResolvers.Add(id, () => resolver());
        return this;
    }

    /// <summary>Connects a YAML service identity to the application's existing Microsoft DI container.</summary>
    public FoundgineYamlHostBindings RegisterService<T>(string id, string kind, string contract, string contractVersion, IServiceProvider services)
        where T : class
    {
        ArgumentNullException.ThrowIfNull(services);
        return RegisterService(id, kind, contract, contractVersion, () => services.GetRequiredService<T>());
    }

    /// <summary>Resolves a previously validated host-owned service without constructing it from YAML.</summary>
    public object ResolveService(string id, string kind, string contract, string contractVersion)
    {
        if (!_services.TryGetValue(id, out var actual) || actual.Kind != kind || actual.Contract != contract || actual.Version != contractVersion)
            throw new InvalidOperationException($"Host service '{id}' is not registered with the requested kind, contract and version.");
        if (!_serviceResolvers.TryGetValue(id, out var resolver))
            throw new InvalidOperationException($"Host service '{id}' has no host-DI resolver.");
        return resolver() ?? throw new InvalidOperationException($"Host-DI resolver for '{id}' returned null.");
    }

    public FoundgineYamlHostBindings RegisterAuthentication(string id, string type, string credentialRef)
    {
        AddUnique(_authentication, id, (Required(type, nameof(type)), Required(credentialRef, nameof(credentialRef))));
        return this;
    }

    public FoundgineYamlHostBindings RegisterEndpoint(string domainId, string endpointId)
    {
        if (!_endpoints.Add((Required(domainId, nameof(domainId)), Required(endpointId, nameof(endpointId)))))
            throw new InvalidOperationException($"Endpoint '{domainId}/{endpointId}' is already registered.");
        return this;
    }

    public FoundgineYamlHostBindings RegisterWorkflow(string id) { AddUnique(_workflows, id); return this; }
    public FoundgineYamlHostBindings RegisterHook(string id) { AddUnique(_hooks, id); return this; }

    /// <summary>Fails closed unless every selected YAML requirement has an exact host registration.</summary>
    public void Validate(FoundgineYamlActivationPlan plan)
    {
        ArgumentNullException.ThrowIfNull(plan);
        var errors = new List<string>();
        foreach (var required in plan.Services)
            if (!_services.TryGetValue(required.Id, out var actual) || actual.Kind != required.Kind || actual.Contract != required.Contract || actual.Version != required.ContractVersion)
                errors.Add($"Service '{required.Id}' is not registered by the host with kind '{required.Kind}', contract '{required.Contract}' version '{required.ContractVersion}'.");
        foreach (var required in plan.Authentication)
            if (!_authentication.TryGetValue(required.Id, out var actual) || actual.Type != required.Type || actual.CredentialRef != required.CredentialRef)
                errors.Add($"Authentication '{required.Id}' is not registered by the host with the declared type and credential reference.");
        foreach (var required in plan.Endpoints)
            if (!_endpoints.Contains((required.DomainId, required.Id)))
                errors.Add($"HTTP endpoint '{required.DomainId}/{required.Id}' is not registered by the host.");
        foreach (var required in plan.Hooks)
        {
            if (!_hooks.Contains(required.Id)) errors.Add($"Hook '{required.Id}' is not registered by the host.");
            if (required.ServiceRef is { } serviceRef && !_services.ContainsKey(serviceRef))
                errors.Add($"Hook '{required.Id}' references host service '{serviceRef}' which is not registered.");
            if (required.EndpointRef is { } endpointRef && !_endpoints.Any(x => x.Id == endpointRef))
                errors.Add($"Hook '{required.Id}' references host endpoint '{endpointRef}' which is not registered.");
            if (required.WorkflowRef is { } workflowRef && !_workflows.Contains(workflowRef))
                errors.Add($"Hook '{required.Id}' references host workflow '{workflowRef}' which is not registered.");
        }
        if (errors.Count != 0) throw new FoundgineYamlConfigurationException(errors);
    }

    private static string Required(string value, string name) => string.IsNullOrWhiteSpace(value)
        ? throw new ArgumentException("Value must not be empty.", name) : value;
    private static void AddUnique<T>(Dictionary<string, T> target, string id, T value)
    {
        id = Required(id, nameof(id));
        if (!target.TryAdd(id, value)) throw new InvalidOperationException($"Host binding '{id}' is already registered.");
    }
    private static void AddUnique(HashSet<string> target, string id)
    {
        id = Required(id, nameof(id));
        if (!target.Add(id)) throw new InvalidOperationException($"Host binding '{id}' is already registered.");
    }
}
