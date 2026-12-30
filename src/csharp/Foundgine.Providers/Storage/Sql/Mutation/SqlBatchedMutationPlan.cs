using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Providers.Storage.Sql.Query;

namespace Foundgine.Providers.Storage.Sql.Mutation;

/// <summary>
/// A provider-specific PostgreSQL mutation plan containing one physical SQL
/// command for the entire logical mutation batch.
/// </summary>
public sealed record SqlBatchedMutationPlan(
    string CommandText,
    IReadOnlyList<SqlParameterBinding> Parameters,
    IReadOnlyList<BatchedGroupMeta> Groups,
    IReadOnlyList<BatchedOperationRowKey> RowKeys,
    IReadOnlyList<MutationDependency> Dependencies)
    : ProviderMutationBatchPlan(BuildOperations(RowKeys.Count))
{
    public int OperationCount => RowKeys.Count;

    /// <summary>Row rules the written values must satisfy before <see cref="CommandText"/> runs.</summary>
    public IReadOnlyList<NewValueCheck> NewValueChecks { get; init; } = [];

    /// <summary>Set by the compiler. A plan without a matching seal is not executed.</summary>
    public string? Seal { get; private init; }

    internal SqlBatchedMutationPlan Sealed() => this with { Seal = Digest() };

    public void EnsureIntegrity() => MutationPlanSeal.Require(Seal, Digest());

    private string Digest() => MutationPlanSeal.Of(CommandText, Parameters, Groups,
        RowKeys.Select(x => x.ToString()), Dependencies.Select(x => x.ToString()), NewValueChecks);

    private static IReadOnlyList<ProviderMutationPlan> BuildOperations(int count) =>
        Enumerable.Range(0, count)
            .Select(_ => (ProviderMutationPlan)new SqlMutationPlan("", [], []))
            .ToArray();
}

/// <summary>
/// Correlates one physical result row to an original mutation operation.
/// Ordinal is the 1-based position inside the group's unnest arrays.
/// </summary>
public sealed record BatchedOperationRowKey(
    int OperationIndex,
    int GroupId,
    int Ordinal);

/// <summary>
/// Metadata required by the batched executor to reconstruct the original
/// per-operation MutationResult list.
/// </summary>
public sealed record BatchedGroupMeta(
    int GroupId,
    IReadOnlyList<int> OperationIndexesByOrdinal,
    bool IsOrdinalAddressable,
    IReadOnlyDictionary<FieldId, Type> ReturnedFieldTypes);
