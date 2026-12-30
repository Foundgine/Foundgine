using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Planning.Mutation;

namespace Foundgine.Providers.Storage.Sql.Mutation;

/// <summary>
/// The row rules a compiled operation enforces. The single-operation compiler refuses to return a plan that enforces
/// something other than what the operation carries. Rules on related rows read by a filter are not covered.
/// </summary>
public sealed record MutationAuthority(
    EntityId Entity,
    MutationKind Kind,
    AuthorizationPredicate? Target,
    AuthorizationPredicate? Values)
{
    public static void Require(MutationOperation operation, MutationAuthority? enforced)
    {
        var expected = new MutationAuthority(operation.Entity.Id, operation.Kind,
            operation.Kind == MutationKind.Create ? null : operation.RowRules?.Target,
            operation.Kind == MutationKind.Delete ? null : operation.RowRules?.Values);
        if (expected != enforced)
            throw new MutationNotAppliedException(
                $"The compiled {operation.Kind} does not enforce the operation's row rules, so it was not executed.");
    }
}
