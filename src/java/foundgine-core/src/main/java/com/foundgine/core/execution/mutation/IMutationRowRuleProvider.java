package com.foundgine.core.execution.mutation;

/**
 * Declares that a mutation execution provider applies {@code MutationOperation.rowRules()}. The engine refuses to
 * hand row-restricted mutations to a provider without this marker, so a rule is never silently ignored.
 */
public interface IMutationRowRuleProvider {}
