package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.MemberRef;
import com.foundgine.core.semantic.configuration.PropertyRef;
import com.foundgine.core.semantic.configuration.PropertyReflection;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * A claim the authenticated identity must carry for a capability, optionally with a specific value and a format.
 * A null format component places no constraint.
 */
record CapabilityEvidence(String claimName, String value, String pattern, Integer minLength, Integer maxLength) {
    CapabilityEvidence(String claimName, String value) { this(claimName, value, null, null, null); }

    /** Null when candidate satisfies the declared format, otherwise the validation reason. */
    String formatError(String candidate) {
        int lowest = minLength == null ? 0 : minLength;
        int highest = maxLength == null ? Integer.MAX_VALUE : maxLength;
        if (candidate.length() < lowest || candidate.length() > highest)
            return maxLength == null ? "Must be at least " + lowest + " characters."
                    : "Must be between " + lowest + " and " + highest + " characters.";
        if (pattern != null && !ClaimFormats.matches(pattern, candidate))
            return "Does not match the required format.";
        return null;
    }
}

/** Conditions attached to one named capability of one role grant. */
record CapabilityCondition(String name, AuthorizationPredicate predicate, Duration maxAge, String authTimeClaim,
        List<CapabilityEvidence> evidence) {
    CapabilityCondition { evidence = List.copyOf(evidence); }
}

/**
 * Conditions for a named capability. Every condition is checked at decision time and fails closed: a missing,
 * malformed or stale value denies the capability and never widens it. The entity grant's own row predicate still
 * applies on top of anything declared here. Claim values are only as trustworthy as the host's authentication.
 */
public final class FoundgineCapabilityBuilder<TActor, TEntity> {
    private AuthorizationPredicate predicate;
    private Duration maxAge;
    private String authTimeClaim = "auth_time";
    private final List<CapabilityEvidence> evidence = new ArrayList<>();

    FoundgineCapabilityBuilder() {}

    /**
     * Restricts the capability to rows where an actor claim equals an entity member, in addition to the entity grant's
     * row predicate. Declare it once.
     */
    public <TValue> FoundgineCapabilityBuilder<TActor, TEntity> whenEquals(
            PropertyRef<TActor, TValue> actorProperty, PropertyRef<TEntity, TValue> entityProperty) {
        if (predicate != null) throw new IllegalStateException("whenEquals(...) may be declared once per capability.");
        MemberRef actor = PropertyReflection.resolve(actorProperty);
        MemberRef entity = PropertyReflection.resolve(entityProperty);
        if (PropertyReflection.box(actor.type()) != PropertyReflection.box(entity.type()))
            throw new IllegalArgumentException("Row predicate member types must match: " + actor.name() + " and " + entity.name());
        predicate = AuthorizationPredicate.equal(
                AuthorizationPredicate.member(AuthorizationPredicate.contextParameter("user"), AuthorizationMemberNames.semantic(actor.name())),
                AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), AuthorizationMemberNames.semantic(entity.name())));
        return this;
    }

    /** Expires the capability {@code maxAge} after authentication, read from the Unix-seconds {@code auth_time} claim. */
    public FoundgineCapabilityBuilder<TActor, TEntity> validFor(Duration maxAge) { return validFor(maxAge, "auth_time"); }

    /**
     * Expires the capability {@code maxAge} after the identity authenticated. A missing, malformed or future-dated
     * value in the named Unix-seconds claim denies the capability.
     */
    public FoundgineCapabilityBuilder<TActor, TEntity> validFor(Duration maxAge, String authTimeClaim) {
        Objects.requireNonNull(maxAge, "maxAge");
        if (maxAge.isZero() || maxAge.isNegative()) throw new IllegalArgumentException("The capability lifetime must be positive.");
        if (authTimeClaim == null || authTimeClaim.isBlank()) throw new IllegalArgumentException("The authentication time claim name is required.");
        if (this.maxAge != null) throw new IllegalStateException("validFor(...) may be declared once per capability.");
        this.maxAge = maxAge;
        this.authTimeClaim = authTimeClaim.trim();
        return this;
    }

    /** Requires a claim to be present with any value. */
    public FoundgineCapabilityBuilder<TActor, TEntity> requiresEvidence(String claimName) { return requiresEvidence(claimName, null); }

    /** Requires a claim to be present with the given value; multi-valued claims match when any value is equal. */
    public FoundgineCapabilityBuilder<TActor, TEntity> requiresEvidence(String claimName, String value) {
        if (claimName == null || claimName.isBlank()) throw new IllegalArgumentException("The evidence claim name is required.");
        var requirement = new CapabilityEvidence(claimName.trim(), value);
        if (!evidence.contains(requirement)) evidence.add(requirement);
        return this;
    }

    /**
     * Requires a claim whose value matches {@code pattern} and has between 1 and 1024 characters.
     * The regular expression is searched in the value; anchor it when a whole-value match is required.
     */
    public FoundgineCapabilityBuilder<TActor, TEntity> requiresEvidenceFormat(String claimName, String pattern) {
        return requiresEvidenceFormat(claimName, pattern, 1, 1024);
    }

    /**
     * Requires a claim value to match a regular expression and inclusive length range. A null pattern means no
     * regular-expression constraint. Arguments must be constants so the AOT processor can mirror them exactly.
     */
    public FoundgineCapabilityBuilder<TActor, TEntity> requiresEvidenceFormat(
            String claimName, String pattern, int minLength, int maxLength) {
        if (claimName == null || claimName.isBlank())
            throw new IllegalArgumentException("The evidence claim name is required.");
        if (minLength < 0 || maxLength < minLength)
            throw new IllegalArgumentException("The length range must satisfy 0 <= minLength <= maxLength.");
        if (pattern != null) java.util.regex.Pattern.compile(pattern);
        var requirement = new CapabilityEvidence(claimName.trim(), null, pattern, minLength, maxLength);
        if (!evidence.contains(requirement)) evidence.add(requirement);
        return this;
    }

    CapabilityCondition build(String name) {
        var sorted = new ArrayList<>(evidence);
        sorted.sort(Comparator.comparing(CapabilityEvidence::claimName)
                .thenComparing(e -> e.value() == null ? "" : e.value())
                .thenComparing(e -> e.pattern() == null ? "" : e.pattern()));
        return new CapabilityCondition(name, predicate, maxAge, authTimeClaim, sorted);
    }
}
