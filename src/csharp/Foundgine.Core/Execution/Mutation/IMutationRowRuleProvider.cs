namespace Foundgine.Core.Execution.Mutation;

/// <summary>
/// Declares that a mutation execution provider applies <c>MutationOperation.RowRules</c>. The engine refuses to hand
/// row-restricted mutations to a provider without this marker, so a rule is never silently ignored.
/// </summary>
public interface IMutationRowRuleProvider;
