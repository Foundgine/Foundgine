using System;
using System.Collections.Generic;

namespace Foundgine.Runtime.Configuration;

/// <summary>Normalized, host-neutral DB/API integration declarations selected from YAML v1.</summary>
public sealed record FoundgineYamlIntegrationPlan(
    string DomainName,
    string DomainVersion,
    string ConfigurationFingerprint,
    IReadOnlyList<FoundgineYamlDatabaseSource> DatabaseSources,
    IReadOnlyList<FoundgineYamlApiSource> ApiSources,
    IReadOnlyList<FoundgineYamlApiDomain> ApiDomains,
    IReadOnlyList<FoundgineYamlOperationBinding> Operations,
    IReadOnlyList<FoundgineYamlMapping> Mappings)
{
    public FoundgineYamlIntegrationPlan(string domainName, string domainVersion, string configurationFingerprint,
        IReadOnlyList<FoundgineYamlDatabaseSource> databaseSources, IReadOnlyList<FoundgineYamlApiSource> apiSources,
        IReadOnlyList<FoundgineYamlApiDomain> apiDomains, IReadOnlyList<FoundgineYamlOperationBinding> operations)
        : this(domainName, domainVersion, configurationFingerprint, databaseSources, apiSources, apiDomains, operations,
            Array.Empty<FoundgineYamlMapping>()) { }
}

public sealed record FoundgineYamlDatabaseSource(
    string ModelName,
    string ModelVersion,
    string ConnectionRef,
    string? Schema,
    string Table,
    IReadOnlyList<string> Key,
    IReadOnlyDictionary<string, string> PropertyMappings);

public sealed record FoundgineYamlApiSource(
    string ModelName, string ModelVersion, string DomainRef, IReadOnlyList<string> EndpointRefs,
    string? AuthenticationRef);

public sealed record FoundgineYamlApiDomain(
    string Id,
    string BaseUrlRef,
    string? AuthenticationRef,
    IReadOnlyList<FoundgineYamlHttpEndpoint> Endpoints);

public sealed record FoundgineYamlHttpEndpoint(
    string Id,
    string Method,
    string Path,
    IReadOnlyDictionary<string, string> Query,
    IReadOnlyDictionary<string, string> Headers,
    string? RequestContract,
    string? ResponseContract,
    string? Timeout,
    string? IdempotencyKey,
    FoundgineYamlRetryPolicy? Retry);

public sealed record FoundgineYamlRetryPolicy(
    int? MaxAttempts,
    string? InitialDelay,
    string? MaxDelay,
    IReadOnlyList<string> RetryOn);

public sealed record FoundgineYamlOperationBinding(
    string ModelName,
    string ModelVersion,
    string Id,
    string Type,
    string? EndpointRef,
    IReadOnlyList<string> HookRefs,
    string? InputContract,
    string? OutputContract,
    IReadOnlyList<string> RequiredClaims,
    string? Timeout,
    string? IdempotencyKey,
    FoundgineYamlRetryPolicy? Retry);

public sealed record FoundgineYamlMapping(string Id, string Kind, string Source, string Target, string? TransformRef, bool Required);
