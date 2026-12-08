using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Execution;

namespace Foundgine.Runtime.Configuration;

/// <summary>Authorization adapter which must delegate to the application's existing Foundgine authorization path.</summary>
public interface IFoundgineYamlOperationAuthorizer
{
    ValueTask<bool> AuthorizeAsync(IntegrationOperationMetadata operation, SecurityExecutionContext? caller, CancellationToken cancellationToken);
}

/// <summary>Host-owned implementation for one YAML operation (HTTP adapter or custom service).</summary>
public interface IFoundgineYamlOperationHandler
{
    Task<ExecutionResult> ExecuteAsync(FoundgineYamlOperationRequest request, IntegrationMetadata integration,
        IntegrationOperationMetadata operation, CancellationToken cancellationToken);
}

public sealed record FoundgineYamlOperationRequest(string DomainName, string DomainVersion, string ModelName,
    string ModelVersion, string OperationId, object? Input, SecurityExecutionContext? Caller);

/// <summary>
/// Dispatches a normalized YAML operation only after the host's Foundgine authorization adapter approves it.
/// This is an integration dispatch bridge, not a replacement for semantic planning or ExecutionIR execution.
/// </summary>
public sealed class FoundgineYamlOperationExecutor
{
    private readonly MetadataRegistry _metadata;
    private readonly IFoundgineYamlOperationAuthorizer _authorizer;
    private readonly IReadOnlyDictionary<string, Func<IFoundgineYamlOperationHandler>> _handlers;

    public FoundgineYamlOperationExecutor(MetadataRegistry metadata, IFoundgineYamlOperationAuthorizer authorizer,
        IReadOnlyDictionary<string, Func<IFoundgineYamlOperationHandler>> handlers)
    {
        _metadata = metadata ?? throw new ArgumentNullException(nameof(metadata));
        _authorizer = authorizer ?? throw new ArgumentNullException(nameof(authorizer));
        _handlers = handlers ?? throw new ArgumentNullException(nameof(handlers));
    }

    public async Task<ExecutionResult> ExecuteAsync(FoundgineYamlOperationRequest request,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        cancellationToken.ThrowIfCancellationRequested();
        var integration = _metadata.GetIntegrationMetadata(request.DomainName, request.DomainVersion);
        var operation = integration.Operations.SingleOrDefault(x =>
            string.Equals(x.ModelName, request.ModelName, StringComparison.Ordinal) &&
            string.Equals(x.ModelVersion, request.ModelVersion, StringComparison.Ordinal) &&
            string.Equals(x.Id, request.OperationId, StringComparison.Ordinal));
        if (operation is null)
            throw new KeyNotFoundException($"YAML operation '{request.ModelName}/{request.ModelVersion}/{request.OperationId}' is not registered.");

        // No handler is resolved and no side effect is possible until authorization succeeds.
        if (!await _authorizer.AuthorizeAsync(operation, request.Caller, cancellationToken).ConfigureAwait(false))
            throw new UnauthorizedAccessException($"YAML operation '{operation.Id}' was denied by the Foundgine authorization adapter.");
        if (!_handlers.TryGetValue(operation.Id, out var resolveHandler) || resolveHandler is null)
            throw new InvalidOperationException($"No host-owned execution handler is registered for YAML operation '{operation.Id}'.");

        cancellationToken.ThrowIfCancellationRequested();
        var handler = resolveHandler() ?? throw new InvalidOperationException($"Host handler resolver for '{operation.Id}' returned null.");
        return await handler.ExecuteAsync(request, integration, operation, cancellationToken).ConfigureAwait(false)
            ?? throw new InvalidOperationException($"Execution handler for '{operation.Id}' returned null.");
    }
}
