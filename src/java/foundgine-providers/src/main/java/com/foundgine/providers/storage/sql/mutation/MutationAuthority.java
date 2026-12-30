package com.foundgine.providers.storage.sql.mutation;

import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.execution.mutation.MutationNotAppliedException;
import com.foundgine.core.semantic.planning.mutation.MutationKind;
import com.foundgine.core.semantic.planning.mutation.MutationOperation;

/**
 * The row rules a compiled operation enforces. The single-operation compiler refuses to return a plan that enforces
 * something other than what the operation carries. Rules on related rows read by a filter are not covered.
 */
public record MutationAuthority(
        EntityId entity,
        MutationKind kind,
        AuthorizationPredicate target,
        AuthorizationPredicate values) {

    public static void require(MutationOperation operation, MutationAuthority enforced) {
        var rules = operation.rowRules();
        var expected =
                new MutationAuthority(
                        operation.entity().id(),
                        operation.kind(),
                        rules == null || operation.kind() == MutationKind.CREATE
                                ? null
                                : rules.target(),
                        rules == null || operation.kind() == MutationKind.DELETE
                                ? null
                                : rules.values());
        if (!expected.equals(enforced))
            throw new MutationNotAppliedException(
                    "The compiled "
                            + operation.kind()
                            + " does not enforce the operation's row rules, so it was not"
                            + " executed.");
    }
}
