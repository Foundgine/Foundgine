using System;
using System.Collections.Generic;

namespace Foundgine.Core.Semantic.Metadata;

/// <summary>Provider-neutral integration metadata compiled from declarative configuration.</summary>
public sealed record IntegrationMetadata(
    string DomainName,
    string DomainVersion,
    string ConfigurationFingerprint,
    IReadOnlyList<DatabaseSourceMetadata> DatabaseSources,
    IReadOnlyList<ApiSourceMetadata> ApiSources,
    IReadOnlyList<ApiDomainMetadata> ApiDomains,
    IReadOnlyList<IntegrationOperationMetadata> Operations)
{
    /// <summary>Declarative semantic/request/response mappings; executable transforms remain host-owned.</summary>
    public IReadOnlyList<IntegrationMappingMetadata> Mappings { get; init; } = Array.Empty<IntegrationMappingMetadata>();

    /// <summary>Selected model contracts: property types, relationship join keys and declared read requirements.</summary>
    public IReadOnlyList<IntegrationModelMetadata> Models { get; init; } = Array.Empty<IntegrationModelMetadata>();

    /// <summary>Authentication references. These are host-owned lookup keys, never credential material.</summary>
    public IReadOnlyList<IntegrationAuthenticationMetadata> Authentication { get; init; } = Array.Empty<IntegrationAuthenticationMetadata>();
}

public sealed record IntegrationModelMetadata(
    string Name, string Version, IReadOnlyList<IntegrationPropertyMetadata> Properties,
    IReadOnlyList<IntegrationRelationshipMetadata> Relationships, IReadOnlyList<string> ReadRequiredClaims,
    bool TenantRequired, IReadOnlyList<string> PolicyRefs);

public sealed record IntegrationPropertyMetadata(string Name, string Type, bool Nullable);

public sealed record IntegrationRelationshipMetadata(
    string Name, string Target, bool Many, string? SourceProperty, string? TargetProperty);

public sealed record IntegrationAuthenticationMetadata(string Id, string Type, string CredentialRef);

public sealed record IntegrationMappingMetadata(string Id, string Kind, string Source, string Target, string? TransformRef, bool Required);

public sealed record DatabaseSourceMetadata(
    string ModelName, string ModelVersion, string ConnectionRef, string? Schema, string Table,
    IReadOnlyList<string> Key, IReadOnlyDictionary<string, string> PropertyMappings);

public sealed record ApiSourceMetadata(
    string ModelName, string ModelVersion, string DomainRef, IReadOnlyList<string> EndpointRefs,
    string? AuthenticationRef);

public sealed record ApiDomainMetadata(
    string Id, string BaseUrlRef, string? AuthenticationRef, IReadOnlyList<ApiEndpointMetadata> Endpoints);

public sealed record ApiEndpointMetadata(
    string Id, string Method, string Path, IReadOnlyDictionary<string, string> Query,
    IReadOnlyDictionary<string, string> Headers, string? RequestContract, string? ResponseContract,
    string? Timeout, string? IdempotencyKey, IntegrationRetryPolicyMetadata? Retry);

public sealed record IntegrationRetryPolicyMetadata(
    int? MaxAttempts, string? InitialDelay, string? MaxDelay, IReadOnlyList<string> RetryOn);

public sealed record IntegrationOperationMetadata(
    string ModelName, string ModelVersion, string Id, string Type, string? EndpointRef,
    IReadOnlyList<string> HookRefs, string? InputContract, string? OutputContract,
    IReadOnlyList<string> RequiredClaims, string? Timeout, string? IdempotencyKey,
    IntegrationRetryPolicyMetadata? Retry);
