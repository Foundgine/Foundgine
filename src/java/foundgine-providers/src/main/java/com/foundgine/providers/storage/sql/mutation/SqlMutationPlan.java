package com.foundgine.providers.storage.sql.mutation;

import com.foundgine.core.execution.mutation.ProviderMutationPlan;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.util.*;

public final class SqlMutationPlan extends ProviderMutationPlan {
    private final String commandText;
    private final List<SqlParameterBinding> parameters;
    private final List<MutationReturnBinding> returnedFields;
    private final String fallbackCommandText;
    private final List<NewValueCheck> newValueChecks;
    private MutationAuthority enforced;
    private String seal;

    public SqlMutationPlan(
            String c, List<SqlParameterBinding> p, List<MutationReturnBinding> r, String f) {
        this(c, p, r, f, List.of());
    }

    public SqlMutationPlan(
            String c,
            List<SqlParameterBinding> p,
            List<MutationReturnBinding> r,
            String f,
            List<NewValueCheck> checks) {
        newValueChecks = List.copyOf(checks);
        commandText = Objects.requireNonNull(c);
        parameters = List.copyOf(p);
        returnedFields = List.copyOf(r);
        fallbackCommandText = f;
    }

    public SqlMutationPlan(String c, List<SqlParameterBinding> p, List<MutationReturnBinding> r) {
        this(c, p, r, null);
    }

    /** The row rules this plan enforces. */
    public MutationAuthority enforced() {
        return enforced;
    }

    /** Used by the compiler. A plan that was not sealed this way is not executed. */
    SqlMutationPlan sealedWith(MutationAuthority authority) {
        var copy =
                new SqlMutationPlan(
                        commandText, parameters, returnedFields, fallbackCommandText, newValueChecks);
        copy.enforced = authority;
        copy.seal = copy.digest();
        return copy;
    }

    /** Refuses a plan that was not compiled, or whose content changed afterwards. */
    public void ensureIntegrity() {
        MutationPlanSeal.require(seal, digest());
    }

    private String digest() {
        return MutationPlanSeal.of(
                commandText, fallbackCommandText, parameters, returnedFields, newValueChecks);
    }

    public String commandText() {
        return commandText;
    }

    public List<SqlParameterBinding> parameters() {
        return parameters;
    }

    public List<MutationReturnBinding> returnedFields() {
        return returnedFields;
    }

    public List<NewValueCheck> newValueChecks() {
        return newValueChecks;
    }

    public String fallbackCommandText() {
        return fallbackCommandText;
    }
}
