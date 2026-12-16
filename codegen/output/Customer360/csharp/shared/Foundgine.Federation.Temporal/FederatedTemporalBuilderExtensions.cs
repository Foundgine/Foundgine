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
        var workflows = DeclaredWorkflows(federation);
        var endpointArray = endpoints.ToArray();
        var endpointCatalog = new FederationDomainEndpointCatalog(endpointArray);
        var resolver = new FederatedDomainCapabilityBindingResolver(
            GeneratedFederationCatalog.Capabilities.Select(x => (x.Domain, x.Name, x.Version)));

        // Every declared workflow is registered once (the catalog is keyed by name); a domain API is registered once
        // however many workflows use it, because the metadata catalog rejects duplicates.
        foreach (var workflow in workflows)
            builder.AddFederatedWorkflow(federation.Plan, workflow.Name, workflow.Version, resolver);
        foreach (var domainName in workflows.SelectMany(workflow => workflow.Domains).Distinct(StringComparer.Ordinal))
        {
            var domain = federation.Domain(domainName)
                ?? throw new ArgumentException($"A declared workflow references unknown domain '{domainName}'.", nameof(federation));
            builder.AddDomainApi(domain.Name, new Uri(domain.Endpoint));
        }

        builder.Services.TryAddSingleton(endpointCatalog);
        builder.Services.TryAddSingleton(federation);
        builder.Services.TryAddSingleton(callerClaimsResolver);
        builder.Services.TryAddSingleton<IWorkflowLoadProbe>(services =>
            new TemporalWorkflowLoadProbe(services.GetRequiredService<Temporalio.Client.ITemporalClient>(),
                services.GetRequiredService<IFoundgineWorkflowStarter>()));
        // Callers never name a workflow: the default target is the declared entry (or the first workflow when none is declared).
        builder.Services.TryAddSingleton<FederatedIntentSubmissionService>(services =>
            new FederatedIntentSubmissionService(
                services.GetRequiredService<FederationDefinition>(), GeneratedFederationCatalog.DefaultTarget,
                services.GetRequiredService<FederationDomainEndpointCatalog>(),
                services.GetRequiredService<ICallerClaimsResolver>(),
                services.GetRequiredService<IFoundgineWorkflowStarter>(),
                services.GetRequiredService<IWorkflowLoadProbe>()));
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
        var workflows = DeclaredWorkflows(federation);
        foreach (var domainName in workflows.SelectMany(workflow => workflow.Domains).Distinct(StringComparer.Ordinal))
        {
            var domain = federation.Domain(domainName)
                ?? throw new ArgumentException($"Federation YAML is missing generated domain '{domainName}'.", nameof(federation));
            result.AddDomainApi(domain.Name, new Uri(domain.Endpoint));
        }
        return result;
    }

    /// <summary>Every workflow in the generated catalog, in registration order; the first one registered wins routing ties.</summary>
    private static IReadOnlyList<Foundgine.Runtime.Configuration.FoundgineYamlFederatedWorkflow> DeclaredWorkflows(FederationDefinition federation) =>
        GeneratedFederationCatalog.Workflows.Select(declared => federation.Plan.Workflows.SingleOrDefault(candidate =>
                string.Equals(candidate.Name, declared.Name, StringComparison.Ordinal))
            ?? throw new ArgumentException($"Federation YAML does not contain workflow '{declared.Name}'.", nameof(federation))).ToArray();
}
