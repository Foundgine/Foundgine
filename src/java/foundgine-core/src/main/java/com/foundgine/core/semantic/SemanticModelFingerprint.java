package com.foundgine.core.semantic;

import com.foundgine.core.abstractions.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Canonical provider-independent SHA-256 fingerprint of a semantic model. */
public final class SemanticModelFingerprint {
    private SemanticModelFingerprint() {}

    public static String compute(SemanticModel model) {
        Objects.requireNonNull(model);
        var canonical = new StringBuilder("foundgine.semantic-contract.v1\n");
        model.entities().stream()
                .sorted((a, b) -> Long.compareUnsigned(a.id().value(), b.id().value()))
                .forEach(
                        e -> {
                            append(canonical, "entity", u(e.id().value()));
                            append(canonical, "name", e.name());
                            append(
                                    canonical,
                                    "identity",
                                    u(e.identity().fieldId().value()),
                                    e.identity().name());
                            appendAliases(canonical, e.effectiveAliases());
                            e.fields().stream()
                                    .sorted((a, b) -> Long.compareUnsigned(a.id().value(), b.id().value()))
                                    .forEach(
                                            f -> {
                                                append(canonical, "field", u(f.id().value()));
                                                append(canonical, "field-name", f.name());
                                                append(
                                                        canonical,
                                                        "field-type",
                                                        canonicalType(f.effectiveSemanticType()));
                                                append(
                                                        canonical,
                                                        "field-capabilities",
                                                        f.capabilities() & 0xFF);
                                                append(canonical, "field-nullable", f.isNullable() ? "True" : "False");
                                                if (f.classification() != null)
                                                    append(canonical, "field-classification", f.classification());
                                                appendAliases(canonical, f.effectiveAliases());
                                                f.effectiveConstraints().stream()
                                                        .sorted(CONSTRAINT_ORDER)
                                                        .forEach(
                                                                c ->
                                                                        append(
                                                                                canonical,
                                                                                "constraint",
                                                                                c.kind().ordinal(),
                                                                                Objects.toString(
                                                                                        c.value(),
                                                                                        ""),
                                                                                decimal(
                                                                                        c
                                                                                                .minimum()),
                                                                                decimal(
                                                                                        c
                                                                                                .maximum())));
                                            });
                            e.relationships().stream()
                                    .sorted((a, b) -> Long.compareUnsigned(a.id().value(), b.id().value()))
                                    .forEach(
                                            r -> {
                                                append(
                                                        canonical,
                                                        "relationship",
                                                        u(r.id().value()),
                                                        r.name(),
                                                        u(r.target().value()),
                                                        r.cardinality().ordinal());
                                                appendAliases(canonical, r.effectiveAliases());
                                            });
                        });
        model.traversals().stream()
                .sorted(
                        TRAVERSAL_ORDER)
                .forEach(
                        t -> {
                            append(
                                    canonical,
                                    "traversal",
                                    u(t.source().value()),
                                    t.name(),
                                    u(t.target().value()));
                            t.path().forEach(r -> append(canonical, "traversal-edge", u(r.value())));
                        });
        try {
            var d = MessageDigest.getInstance("SHA-256");
            var bytes = d.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            var out = new StringBuilder(64);
            for (byte b : bytes) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Unsigned decimal, matching the C# {@code ulong} identity values. */
    private static String u(long v) {
        return Long.toUnsignedString(v);
    }

    /** Plain decimal without trailing zeros; the same text the C# encoder produces. */
    private static String decimal(java.math.BigDecimal v) {
        return v == null || v.signum() == 0 ? (v == null ? "" : "0") : v.stripTrailingZeros().toPlainString();
    }

    /** C# {@code StringComparer.OrdinalIgnoreCase}: upper-case by code point, then compare UTF-16 ordinally. */
    private static String upper(String s) {
        var b = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> b.appendCodePoint(Character.toUpperCase(cp)));
        return b.toString();
    }

    private static final Comparator<String> ORDINAL_IGNORE_CASE = Comparator.comparing(SemanticModelFingerprint::upper);

    private static final Comparator<java.math.BigDecimal> NULLS_FIRST_NUMERIC =
            Comparator.nullsFirst(Comparator.<java.math.BigDecimal>naturalOrder());

    /** Source id as unsigned 64-bit, then name ordinally, as in C#. */
    private static final Comparator<SemanticTraversal> TRAVERSAL_ORDER =
            Comparator.<SemanticTraversal, Long>comparing(t -> t.source().value(), Long::compareUnsigned)
                    .thenComparing(SemanticTraversal::name);

    /** Kind, then value (ordinal, null first), then minimum and maximum numerically (null first), as in C#. */
    private static final Comparator<SemanticConstraint> CONSTRAINT_ORDER =
            Comparator.comparingInt((SemanticConstraint c) -> c.kind().ordinal())
                    .thenComparing(SemanticConstraint::value, Comparator.nullsFirst(Comparator.<String>naturalOrder()))
                    .thenComparing(SemanticConstraint::minimum, NULLS_FIRST_NUMERIC)
                    .thenComparing(SemanticConstraint::maximum, NULLS_FIRST_NUMERIC);

    private static void appendAliases(StringBuilder b, List<SemanticAlias> a) {
        a.stream()
                .sorted(
                        Comparator.comparing(SemanticAlias::name, ORDINAL_IGNORE_CASE)
                                .thenComparing(SemanticAlias::name))
                .forEach(x -> append(b, "alias", x.name(), x.weight() == null ? "" : x.weight()));
    }

    private static void append(StringBuilder b, String kind, Object... values) {
        b.append(kind);
        for (Object v : values) {
            String s = String.valueOf(v);
            b.append('|').append(s.length()).append(':').append(s);
        }
        b.append('\n');
    }

    /** Self-delimiting: name and every member are length-prefixed and the member count is stated. */
    private static String canonicalEnum(SemanticType.EnumType e) {
        var b = new StringBuilder("enum:").append(e.name().length()).append(':').append(e.name());
        b.append(';').append(e.members().size());
        for (var m : e.members()) b.append(';').append(m.length()).append(':').append(m);
        return b.toString();
    }

    /** The C# enum member names, which the C# encoder prints. */
    private static String scalarName(SemanticScalarKind kind) {
        return switch (kind) {
            case STRING -> "String";
            case INT32 -> "Int32";
            case INT64 -> "Int64";
            case DECIMAL -> "Decimal";
            case BOOLEAN -> "Boolean";
            case DATETIME -> "DateTime";
            case GUID -> "Guid";
            case BYTES -> "Bytes";
        };
    }

    private static String canonicalType(SemanticType t) {
        return switch (t) {
            case SemanticType.Scalar x -> "scalar:" + scalarName(x.kind());
            case SemanticType.EnumType x -> canonicalEnum(x);
            case SemanticType.ObjectType x -> "object:" + x.name();
            case SemanticType.CollectionType x -> "collection:" + canonicalType(x.elementType());
        };
    }
}
