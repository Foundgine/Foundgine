# Foundgine.Runtime

## Purpose

`Foundgine.Runtime` is the application-facing execution boundary of Foundgine 3.x. It turns resolved semantic intent into controlled execution while keeping authorization, planning, approvals, routing, and execution policy outside individual providers.

## Small application-facing surface

A normal application should need very little of the runtime API. Optional capabilities are opt-in;
plain Foundgine does not enable grounding, graph retrieval, high assurance, audit evidence, or any
other optional capability unless the application explicitly configures it:

```csharp
services.AddFoundgine(model, authorizationPolicy);

// Or discover the semantic model from structural metadata:
services.AddFoundgine(options =>
{
    options.UseMetadata(metadata);
});

// Resolve through DI
IFoundgineExecutor foundgine = ...;
var result = await foundgine.ExecuteAsync(request);
```

Start with `IFoundgineExecutor`, which intentionally exposes only the two `ExecuteAsync` overloads. Use the full `IFoundgine` interface only when you need capability discovery, dry-run or approval workflows. Dry-run/approval, mutation, discovery,
routing and control-plane APIs are advanced surfaces; they are available when a
scenario needs them, but they are not prerequisites for basic execution.

Provider authors normally work against the contracts in
`Foundgine.Core.Execution` (`IExecutionProvider`, `IProviderPlanCompiler`, and
related provider-neutral plan types) rather than runtime internals.

## What this package provides

- `IFoundgineExecutor` as the minimal two-method execution surface, plus the full `IFoundgine` and mutation APIs for advanced workflows.
- Foundgine read/query and mutation orchestration.
- Dependency-injection registration and runtime options.
- Semantic resolution-to-plan execution coordination.
- Plan approval, dry-run and runtime src/csharp/security/resource validation.
- Provider dispatch and execution orchestration over contracts defined in `Foundgine.Core.Execution`.
- Task routing.
- Control-plane facilities for authority recovery and AI-agent tool-call governance, including registry, risk/policy checks, approvals and audit-related contracts.

## Application-owned open-intent contract

`IFoundgineIntentHandler` is the application boundary used by the REST, GraphQL and MCP integrations. It accepts a `FoundgineIntentRequest` and the authenticated `ClaimsPrincipal` supplied by the host, and returns a `FoundgineIntentResult`. The intent payload has no identity or authority fields. Applications implement this interface to connect their domain-specific policies and execution service; protocol adapters do not implement semantic authorization or business logic.

The result carries a transport-neutral `FoundgineIntentOutcome` (`Succeeded`, `Unauthenticated`, `Forbidden`, `InvalidIntent`, `Timeout` or `Failed`) with an optional application error code and caller-safe message. It has no HTTP status; each adapter translates the outcome into its own protocol.

`IFoundgineIntentPrincipalProvider` is the host-owned identity source for adapters that need ambient request or session identity (GraphQL and MCP). ASP.NET Core hosts can call `AddFoundgineIntentHttpPrincipal()` from `Foundgine.Providers.Tools.Http`; non-HTTP hosts can supply a provider backed by their authenticated session. Missing or unauthenticated principals must fail closed.

The contract types are in the `Foundgine.Runtime` namespace. `ReadIntent` and its compiler remain in `Foundgine.Core`.

## Intent handler template

Most of an `IFoundgineIntentHandler` is the same in every domain API. `FoundgineIntentHandlerBase<TCaller>` implements that part, so an application writes only what is its own: how to resolve its caller and what the three read operations return.

```csharp
public sealed class OrdersIntentHandler(OrdersService service) : FoundgineIntentHandlerBase<OrdersCaller>
{
    protected override OrdersCaller ResolveCaller(ClaimsPrincipal principal) => OrdersCaller.From(principal);

    protected override Task<object?> ExecuteAsync(
        OrdersCaller caller, string intentJson, FoundgineIntentRequest request, CancellationToken ct) =>
        service.ExecuteAsync(caller, intentJson, ct);

    protected override object? Explain(OrdersCaller caller, string intentJson, FoundgineIntentRequest request) =>
        service.Explain(caller, intentJson);

    protected override object? Capabilities(OrdersCaller caller, FoundgineIntentRequest request) =>
        service.Capabilities(caller);
}
```

The base class handles the null and unauthenticated checks, requires a non-blank intent for execute and explain, honours cancellation (an `OperationCanceledException` propagates) and turns every other failure into a `FoundgineIntentResult`. `Classify` is the single place for that mapping. Its default answers with fixed, caller-safe text and never exposes exception messages: `UnauthorizedAccessException` is Unauthenticated, `ArgumentException`, `FormatException` and `JsonException` are InvalidIntent, `TimeoutException` is Timeout and anything else is Failed. Override it to map domain exceptions (for example to Forbidden) and call `base.Classify` for the rest. If an override of `Classify` itself throws, the exception escapes `HandleAsync`.

Mutations fail closed with `mutation_not_supported` until the application overrides `SupportsMutations` to return true and implements `MutateAsync`. Register the finished handler as `IFoundgineIntentHandler` and add `AddFoundgineIntentHooks<THooks>()` for before and after logic. The Java runtime has the same template, and the `intent-handler-base-scenarios.json` conformance vectors keep the two in step.

## Domain API intent hooks

`FoundgineIntentBoundaryHooks` adds business logic around an intent in a domain API. Override `BeforeIntentAsync` to continue (return null) or to reject the intent with a failure result, and `AfterIntentAsync` for cleanup, audit or notification. The before method runs **before** the application boundary authorizes the intent, so it must not treat a request as permitted. A hook cannot return a successful result: it may not stand in for execution, and doing so fails the intent with `InvalidOperationException`.

`FoundgineHookedIntentHandler` wraps an `IFoundgineIntentHandler` and `FoundgineHookedMutationDispatcher` wraps an `IFoundgineMutationDispatcher`. In an ASP.NET Core host, `AddFoundgineIntentHooks<THooks>()` (in `Foundgine.Providers.Tools.Http`) wraps both registrations, so the HTTP, GraphQL and MCP adapters all run the hooks. Call it after registering the handler and dispatcher. A dispatcher that delegates to the handler still counts as one intent, so its hooks run once.

The lifecycle, which the Java runtime shares and the `intent-hook-lifecycle-scenarios.json` conformance vectors pin down:

- Hooks run only for an authenticated caller. For any other caller the handler answers directly and no hook runs.
- The after method always runs, including after a rejection, a failure of the before method or a failure of the intent itself. It receives a null result when the intent threw, and `scope.Failure` holds the exception, which is then rethrown.
- The after method cannot change the outcome, because a mutation may already be committed. If it throws, `OnAfterIntentError` is called (the default writes to `Trace`) and the original result or failure stands.
- The after method gets `CancellationToken.None`, so cleanup runs even when the caller has gone away.

## What it does not provide

`Foundgine.Runtime` is not a storage provider and does not host GraphQL or MCP. It also does not supply an LLM client. Concrete integrations are supplied by `Foundgine.Providers` and `Foundgine.Extensions`.

## What is expected from the consumer

The application must compose a semantic model, authorization/security policy and one or more concrete providers. Register the runtime through dependency injection and configure the policies appropriate to the application. The runtime is responsible for enforcing the execution boundary; it does not invent your domain model or storage configuration.

## Install

```bash
dotnet add package Foundgine.Runtime --version 3.4.10
```

## Typical relationship

`Foundgine.Core` → `Foundgine.Runtime` → provider/integration packages. Most applications will use `Foundgine.Runtime` together with `Foundgine.Providers` rather than using the runtime alone.
