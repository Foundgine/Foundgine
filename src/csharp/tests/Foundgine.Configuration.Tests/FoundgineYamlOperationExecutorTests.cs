using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlOperationExecutorTests
{
    private sealed class Authorizer(bool allow) : IFoundgineYamlOperationAuthorizer
    {
        public ValueTask<bool> AuthorizeAsync(IntegrationOperationMetadata operation, SecurityExecutionContext? caller,
            CancellationToken cancellationToken) => ValueTask.FromResult(allow);
    }

    private sealed class CountingHandler : IFoundgineYamlOperationHandler
    {
        public int Calls;

        public Task<ExecutionResult> ExecuteAsync(FoundgineYamlOperationRequest request, IntegrationMetadata integration,
            IntegrationOperationMetadata operation, CancellationToken cancellationToken)
        {
            Interlocked.Increment(ref Calls);
            return Task.FromResult(new ExecutionResult(Array.Empty<ExecutionRow>()));
        }
    }

    private static MetadataRegistry Registry()
    {
        var registry = new MetadataRegistry();
        var operation = new IntegrationOperationMetadata("Customer", "v1", "GetCustomer", "read", "get-customer",
            Array.Empty<string>(), null, null, new[] { "customers.read" }, null, null, null);
        registry.Register(new IntegrationMetadata("CustomerManagement", "v1", "fingerprint",
            Array.Empty<DatabaseSourceMetadata>(), Array.Empty<ApiSourceMetadata>(), Array.Empty<ApiDomainMetadata>(),
            new[] { operation }));
        return registry;
    }

    private static FoundgineYamlOperationExecutor Executor(bool allow, CountingHandler handler) =>
        new(Registry(), new Authorizer(allow),
            new Dictionary<string, Func<IFoundgineYamlOperationHandler>> { ["GetCustomer"] = () => handler });

    private static FoundgineYamlOperationRequest Req(string op = "GetCustomer") => new(
        "CustomerManagement", "v1", "Customer", "v1", op, new Dictionary<string, object?> { ["id"] = "c-1" }, null);

    [Fact]
    public async Task AuthorizesBeforeInvokingTheHostHandler()
    {
        var handler = new CountingHandler();
        Assert.NotNull(await Executor(true, handler).ExecuteAsync(Req()));
        Assert.Equal(1, handler.Calls);
    }

    [Fact]
    public async Task DeniedOperationNeverInvokesTheHostHandler()
    {
        var handler = new CountingHandler();
        await Assert.ThrowsAsync<UnauthorizedAccessException>(() => Executor(false, handler).ExecuteAsync(Req()));
        Assert.Equal(0, handler.Calls);
    }

    [Fact]
    public async Task UnknownOperationFailsBeforeAuthorizationOrHandler()
    {
        var handler = new CountingHandler();
        await Assert.ThrowsAsync<KeyNotFoundException>(() => Executor(true, handler).ExecuteAsync(Req("Nope")));
        Assert.Equal(0, handler.Calls);
    }

    [Fact]
    public async Task MissingHandlerFailsClosedAfterAuthorization()
    {
        var executor = new FoundgineYamlOperationExecutor(Registry(), new Authorizer(true),
            new Dictionary<string, Func<IFoundgineYamlOperationHandler>>());
        await Assert.ThrowsAsync<InvalidOperationException>(() => executor.ExecuteAsync(Req()));
    }
}
