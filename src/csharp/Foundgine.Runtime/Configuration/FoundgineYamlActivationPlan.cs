using System.Collections.Generic;

namespace Foundgine.Runtime.Configuration;

/// <summary>Validated, host-neutral instructions for activating YAML-declared integrations.</summary>
public sealed record FoundgineYamlActivationPlan(
    string DomainName, string DomainVersion, string ConfigurationFingerprint,
    IReadOnlyList<FoundgineYamlModelBinding> Models,
    IReadOnlyList<FoundgineYamlServiceRequirement> Services,
    IReadOnlyList<FoundgineYamlAuthenticationRequirement> Authentication,
    IReadOnlyList<FoundgineYamlEndpointRequirement> Endpoints,
    IReadOnlyList<FoundgineYamlHookRequirement> Hooks);

public sealed record FoundgineYamlModelBinding(string Name, string Version, string Classification,
    FoundgineYamlDatabaseBinding? Database, FoundgineYamlApiBinding? Api);
public sealed record FoundgineYamlDatabaseBinding(string ConnectionRef, string? Schema, string Table,
    IReadOnlyList<string> Key, IReadOnlyDictionary<string, string> PropertyMappings);
public sealed record FoundgineYamlApiBinding(string DomainRef, IReadOnlyList<string> EndpointRefs, string? AuthenticationRef);
public sealed record FoundgineYamlServiceRequirement(string Id, string Kind, string Contract, string ContractVersion);
public sealed record FoundgineYamlAuthenticationRequirement(string Id, string Type, string CredentialRef);
public sealed record FoundgineYamlEndpointRequirement(string DomainId, string Id, string Method, string Path);

public sealed record FoundgineYamlHookRequirement(string ModelName, string ModelVersion, string Id, string Type, string? ServiceRef, string? EndpointRef, string? WorkflowRef);
