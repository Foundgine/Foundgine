using System;
using System.Collections.Generic;
using System.Linq;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Runtime.Configuration;

/// <summary>Credential material resolved by the host for one adapter call. Never serialized, cached or logged by Foundgine.</summary>
public sealed class FoundgineYamlResolvedCredential(string type, string secret)
{
    public string Type { get; } = type ?? throw new ArgumentNullException(nameof(type));
    public string Secret { get; } = secret ?? throw new ArgumentNullException(nameof(secret));
    public override string ToString() => $"{Type} credential (redacted)";
}

/// <summary>Host-owned credential lookup. The YAML only carries a reference; this resolves it at call time.</summary>
public interface IFoundgineYamlCredentialProvider
{
    /// <summary>Returns the credential for an authentication declaration, or null when the host cannot resolve it.</summary>
    FoundgineYamlResolvedCredential? Resolve(IntegrationAuthenticationMetadata authentication);
}

/// <summary>What a source adapter is allowed to use for one segment: its credential and the trusted claims it may forward.</summary>
public sealed record FoundgineYamlAdapterContext(
    FoundgineYamlResolvedCredential? Credential, IReadOnlySet<string> PropagatedClaims);

public static class FoundgineYamlAdapterContextFactory
{
    /// <summary>
    /// Builds the adapter context for one source segment. Fails closed when the caller lacks a required claim, when the
    /// authentication reference is unknown, or when the host cannot resolve a credential of the declared type.
    /// Only the claims the segment requires are propagated (least privilege). Error messages never contain claim values or secrets.
    /// </summary>
    public static FoundgineYamlAdapterContext Create(
        IntegrationMetadata integration,
        string modelName,
        string? authenticationRef,
        IReadOnlyCollection<string> requiredClaims,
        IReadOnlyCollection<string> callerClaims,
        IFoundgineYamlCredentialProvider credentials)
    {
        ArgumentNullException.ThrowIfNull(integration);
        ArgumentNullException.ThrowIfNull(requiredClaims);
        ArgumentNullException.ThrowIfNull(callerClaims);
        ArgumentNullException.ThrowIfNull(credentials);

        var granted = new HashSet<string>(callerClaims, StringComparer.Ordinal);
        if (requiredClaims.Any(x => !granted.Contains(x)))
            throw new UnauthorizedAccessException($"The caller does not hold the claims required to read '{modelName}'.");

        FoundgineYamlResolvedCredential? credential = null;
        if (authenticationRef is not null)
        {
            var authentication = integration.Authentication.FirstOrDefault(x => x.Id == authenticationRef)
                ?? throw new InvalidOperationException($"Authentication '{authenticationRef}' is not declared by this integration.");
            credential = credentials.Resolve(authentication)
                ?? throw new InvalidOperationException($"The host could not resolve authentication '{authenticationRef}'.");
            if (!string.Equals(credential.Type, authentication.Type, StringComparison.Ordinal))
                throw new InvalidOperationException($"Authentication '{authenticationRef}' resolved to a credential of the wrong type.");
        }
        return new FoundgineYamlAdapterContext(credential, new HashSet<string>(requiredClaims, StringComparer.Ordinal));
    }
}
