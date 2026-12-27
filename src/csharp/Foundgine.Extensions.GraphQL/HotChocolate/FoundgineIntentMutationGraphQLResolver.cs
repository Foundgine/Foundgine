using System.Text;
using System.Text.Json;
using Foundgine.Runtime;
using HotChocolate;
using HotChocolate.Types;
using Microsoft.AspNetCore.Http;

namespace Foundgine.Extensions.GraphQL.HotChocolate;

/// <summary>
/// Reusable Hot Chocolate mutation type exposing the application's <see cref="IFoundgineMutationDispatcher"/>.
/// Register it only when the application has a dispatcher. The caller principal is obtained from a host-owned
/// principal provider, never from GraphQL arguments. The correlation id is the request's
/// <c>X-Correlation-ID</c> header, as on the HTTP mutation route, or a generated one.
/// </summary>
public sealed class FoundgineIntentMutationGraphQLResolver
{
    public const int MaxMutationBytes = FoundgineIntentGraphQLResolver.MaxIntentBytes;

    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    /// <summary>Hand the command body to the dispatcher as the GraphQL <c>foundgineMutation</c> field.</summary>
    [GraphQLName("foundgineMutation")]
    [GraphQLType(typeof(AnyType))]
    public async Task<JsonElement> FoundgineMutation(
        [Service] IFoundgineMutationDispatcher dispatcher,
        [Service] IFoundgineIntentPrincipalProvider principalProvider,
        [GraphQLType(typeof(NonNullType<AnyType>))] JsonElement mutation,
        [Service] IEnumerable<IHttpContextAccessor> accessors,
        CancellationToken cancellationToken = default)
    {
        var caller = principalProvider.GetCurrentPrincipal();
        if (caller is null || caller.Identity?.IsAuthenticated != true)
            throw GraphQLError("unauthenticated", "An authenticated caller is required.");

        var json = mutation.ValueKind == JsonValueKind.String ? mutation.GetString()! : mutation.GetRawText();
        if (Encoding.UTF8.GetByteCount(json) > MaxMutationBytes)
            throw GraphQLError("invalid_intent", $"A mutation may not exceed {MaxMutationBytes} bytes.");

        var correlationId = FoundgineIntentGraphQLResolver.CorrelationIdFor(accessors);

        FoundgineIntentResult result;
        try
        {
            result = await dispatcher
                .DispatchAsync(json, caller, correlationId, cancellationToken)
                .ConfigureAwait(false);
        }
        catch (Exception exception) when (exception is not (OperationCanceledException or GraphQLException))
        {
            // The dispatcher classifies its own failures; anything that escapes it is never described to the client.
            throw GraphQLError("internal_error", "The mutation could not be completed.");
        }

        if (!result.Succeeded)
            throw GraphQLError(result.ErrorCode ?? "mutation_failed", result.ErrorMessage ?? "The mutation could not be completed.");

        using var document = JsonDocument.Parse(JsonSerializer.Serialize(result.Data, JsonOptions));
        return document.RootElement.Clone();
    }

    private static GraphQLException GraphQLError(string code, string message) =>
        new(ErrorBuilder.New().SetMessage(message).SetCode(code).Build());
}
