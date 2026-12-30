using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Providers.Storage.Sql.Query;

namespace Foundgine.Providers.Storage.Sql.Mutation;

public sealed record SqlMutationPlan(
    string CommandText,
    IReadOnlyList<SqlParameterBinding> Parameters,
    IReadOnlyList<MutationReturnBinding> ReturnedFields,
    string? FallbackCommandText = null) : ProviderMutationPlan
{
    /// <summary>Row rules the written values must satisfy before <see cref="CommandText"/> runs.</summary>
    public IReadOnlyList<NewValueCheck> NewValueChecks { get; init; } = [];

    /// <summary>The row rules this plan enforces.</summary>
    public MutationAuthority? Enforced { get; init; }

    /// <summary>Set by the compiler. A plan without a matching seal is not executed.</summary>
    public string? Seal { get; private init; }

    internal SqlMutationPlan Sealed() => this with { Seal = Digest() };

    public void EnsureIntegrity() => MutationPlanSeal.Require(Seal, Digest());

    private string Digest() =>
        MutationPlanSeal.Of(CommandText, FallbackCommandText, Parameters, ReturnedFields, NewValueChecks);
}

public sealed record MutationReturnBinding(
    FieldId FieldId,
    string ResultName);

public sealed record SqlMutationBatchPlan(
    IReadOnlyList<SqlMutationPlan> Operations,
    IReadOnlyList<Foundgine.Core.Semantic.Planning.Mutation.MutationDependency> Dependencies)
    : Foundgine.Core.Execution.Mutation.ProviderMutationBatchPlan(Operations)
{
    public new IReadOnlyList<SqlMutationPlan> Operations { get; init; } = Operations;
}
