package com.foundgine.providers.storage.sql.query;

import com.foundgine.core.semantic.query.MutationRowRules;
import com.foundgine.core.semantic.query.RelatedRowAuthorization;
import java.util.List;
import com.foundgine.core.abstractions.RelationshipId;
import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.query.SemanticQueryOptions;

import java.util.Collection;

/** Applies the authorizer's row rules inside related-row subqueries. */
public final class RelatedRowFilter {
    private static final RelatedRowFilter NONE = new RelatedRowFilter(null, false);

    private final List<RelatedRowAuthorization> rules;
    private final boolean required;

    private RelatedRowFilter(List<RelatedRowAuthorization> rules, boolean required) {
        this.rules = rules;
        this.required = required;
    }

    /** For callers that do not carry row rules. */
    public static RelatedRowFilter none() {
        return NONE;
    }

    /**
     * @param rowSecured whether any node of the plan carries a row rule. When true, or when the
     *     options were authorized, a subquery without a recorded rule is refused.
     */
    public static RelatedRowFilter of(SemanticQueryOptions options, boolean rowSecured) {
        boolean authorized = options != null && options.relatedAuthorization() != null;
        return new RelatedRowFilter(
                options == null ? null : options.relatedAuthorization(), rowSecured || authorized);
    }

    /** Rules of an authorized mutation: every related read must have one. */
    public static RelatedRowFilter of(MutationRowRules mutation) {
        return mutation == null ? NONE : new RelatedRowFilter(mutation.related(), true);
    }

    /** Returns {@code ""} or {@code " AND (rule)"} for the related rows aliased {@code alias}. */
    public String condition(
            RelationshipId relationship,
            EntityMetadata target,
            String alias,
            Collection<SqlParameterBinding> parameters) {
        if (rules != null) {
            for (var rule : rules) {
                if (!rule.relationship().equals(relationship)) continue;
                return rule.predicate() == null
                        ? ""
                        : " AND ("
                                + SqlAuthorizationWriter.write(
                                        rule.predicate(), target, alias, parameters)
                                + ")";
            }
        }
        if (required)
            throw new IllegalStateException(
                    "Relationship '"
                            + relationship
                            + "' is used by a filter or ordering without an authorization rule; "
                            + "authorize the operation against the semantic contract.");
        return "";
    }
}
