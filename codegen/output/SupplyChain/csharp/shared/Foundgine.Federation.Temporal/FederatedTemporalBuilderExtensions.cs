using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Federation;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Foundgine.Federation.Temporal;

public static class FederatedTemporalBuilderExtensions
{
    /// <summary>
    /// API-side registration: binds the compiled Runtime YAML workflow, trusted domain endpoints and caller
    /// claims resolver, and exposes the server-side intent submission service through DI.
    /// </summary>
    public static FoundgineTemporalBuilder AddFederatedIntentSubmission(
        this FoundgineTemporalBuilder builder,
        FederationDefinition federation,
        IEnumerable<IDomainEndpoint> endpoints,
        ICallerClaimsResolver callerClaimsResolver)
    {
        ArgumentNullException.ThrowIfNull(builder);
        ArgumentNullException.ThrowIfNull(federation);
        ArgumentNullException.ThrowIfNull(endpoints);
        ArgumentNullException.ThrowIfNull(callerClaimsResolver);
        GeneratedFederationCatalog.Validate(federation);
        var workflow = federation.Plan.Workflows.SingleOrDefault(candidate =>
            string.Equals(candidate.Name, GeneratedFederationCatalog.WorkflowName, StringComparison.Ordinal))
            ?? throw new ArgumentException($"Federation YAML does not contain workflow '{GeneratedFederationCatalog.WorkflowName}'.", nameof(federation));
        var endpointArray = endpoints.ToArray();
        var endpointCatalog = new FederationDomainEndpointCatalog(endpointArray);
        var resolver = new FederatedDomainCapabilityBindingResolver(
            GeneratedFederationCatalog.Capabilities.Select(x => (x.Domain, x.Name, x.Version)));

        builder.AddFederatedWorkflow(federation.Plan, workflow.Name, workflow.Version, resolver);
        foreach (var domainName in workflow.Domains)
        {
            var domain = federation.Domain(domainName)
                ?? throw new ArgumentException($"Workflow '{workflow.Name}' references unknown domain '{domainName}'.", nameof(federation));
            builder.AddDomainApi(domain.Name, new Uri(domain.Endpoint));
        }

        builder.Services.TryAddSingleton(endpointCatalog);
        builder.Services.TryAddSingleton(federation);
        builder.Services.TryAddSingleton(workflow);
        builder.Services.TryAddSingleton(callerClaimsResolver);
        builder.Services.TryAddSingleton<FederatedIntentSubmissionService>(services =>
            new FederatedIntentSubmissionService(
                services.GetRequiredService<FederationDefinition>(), services.GetRequiredService<Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow>(),
                services.GetRequiredService<FederationDomainEndpointCatalog>(),
                services.GetRequiredService<ICallerClaimsResolver>(),
                services.GetRequiredService<IFoundgineWorkflowStarter>()));
        return builder;
    }

    /// <summary>
    /// Worker-side registration: installs the generic capability activity over host-owned domain endpoints.
    /// The host must register an IFederationDomainCredentialProvider before the worker starts.
    /// </summary>
    public static FoundgineTemporalBuilder AddFederatedDomainCapabilityExecution(
        this FoundgineTemporalBuilder builder, IEnumerable<IDomainEndpoint> endpoints)
    {
        ArgumentNullException.ThrowIfNull(builder);
        ArgumentNullException.ThrowIfNull(endpoints);
        builder.Services.TryAddSingleton(new FederationDomainEndpointCatalog(endpoints));
        builder.AddOperation<FederatedDomainCapabilityOperation>();
        return builder;
    }

    /// <summary>Worker-side overload that also registers the domain metadata URLs from the federation YAML.</summary>
    public static FoundgineTemporalBuilder AddFederatedDomainCapabilityExecution(
        this FoundgineTemporalBuilder builder, FederationDefinition federation, IEnumerable<IDomainEndpoint> endpoints)
    {
        ArgumentNullException.ThrowIfNull(federation);
        GeneratedFederationCatalog.Validate(federation);
        var result = builder.AddFederatedDomainCapabilityExecution(endpoints);
        var workflow = federation.Plan.Workflows.SingleOrDefault(candidate =>
            string.Equals(candidate.Name, GeneratedFederationCatalog.WorkflowName, StringComparison.Ordinal))
            ?? throw new ArgumentException($"Federation YAML does not contain workflow '{GeneratedFederationCatalog.WorkflowName}'.", nameof(federation));
        foreach (var domainName in workflow.Domains)
        {
            var domain = federation.Domain(domainName)
                ?? throw new ArgumentException($"Federation YAML is missing generated domain '{domainName}'.", nameof(federation));
            result.AddDomainApi(domain.Name, new Uri(domain.Endpoint));
        }
        return result;
    }
}
