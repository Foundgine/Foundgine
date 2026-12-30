package com.foundgine.core.execution.security;

import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;

/**
 * The meaning of a row rule for code that evaluates it in process. It is three-valued like SQL: null means unknown, and
 * a row or value is allowed only when the rule is true. A missing value therefore never matches, not even another
 * missing value.
 */
public final class RowRuleEvaluator {
    private RowRuleEvaluator() {}

    /** {@code resource} reads a row member by name; {@code claim} reads a context value by path. */
    public static Boolean evaluate(
            AuthorizationPredicate node,
            Function<String, Object> resource,
            Function<String, Object> claim) {
        return switch (node.kind()) {
            case AND -> {
                var l = evaluate(node.left(), resource, claim);
                var r = evaluate(node.right(), resource, claim);
                if (Boolean.FALSE.equals(l) || Boolean.FALSE.equals(r)) yield Boolean.FALSE;
                yield l == null || r == null ? null : Boolean.TRUE;
            }
            case OR -> {
                var l = evaluate(node.left(), resource, claim);
                var r = evaluate(node.right(), resource, claim);
                if (Boolean.TRUE.equals(l) || Boolean.TRUE.equals(r)) yield Boolean.TRUE;
                yield l == null || r == null ? null : Boolean.FALSE;
            }
            case NOT -> {
                var v = evaluate(node.left(), resource, claim);
                yield v == null ? null : !v;
            }
            case EQUAL -> same(node, resource, claim);
            case NOT_EQUAL -> {
                var v = same(node, resource, claim);
                yield v == null ? null : !v;
            }
            default -> operand(node, resource, claim) instanceof Object value
                    ? asBoolean(value instanceof Constant c ? c.text() : value)
                    : null;
        };
    }

    private static Boolean asBoolean(Object value) {
        if (value instanceof Boolean b) return b;
        if ("true".equals(value)) return Boolean.TRUE;
        return "false".equals(value) ? Boolean.FALSE : null;
    }

    private record Constant(String text) {}

    private static Object operand(
            AuthorizationPredicate node,
            Function<String, Object> resource,
            Function<String, Object> claim) {
        if (node.kind() == AuthorizationPredicateKind.CONSTANT)
            return node.value() == null || node.value().equals("null") ? null : new Constant(node.value());
        if (node.kind() != AuthorizationPredicateKind.MEMBER_ACCESS) return null;
        return switch (node.left().kind()) {
            case RESOURCE_PARAMETER -> resource.apply(node.name());
            case CONTEXT_PARAMETER -> claim.apply(node.left().name() + "." + node.name());
            default -> null;
        };
    }

    private static Boolean same(
            AuthorizationPredicate node,
            Function<String, Object> resource,
            Function<String, Object> claim) {
        var left = operand(node.left(), resource, claim);
        var right = operand(node.right(), resource, claim);
        if (left == null || right == null) return null;
        if (left instanceof Constant c) left = typed(c.text(), right);
        if (right instanceof Constant c) right = typed(c.text(), left);
        if (left == null || right == null) return null;
        if (left instanceof Number && right instanceof Number) {
            try {
                return new BigDecimal(left.toString()).compareTo(new BigDecimal(right.toString())) == 0;
            } catch (NumberFormatException notFinite) {
                return null;
            }
        }
        if (left instanceof UUID || right instanceof UUID) {
            var l = uuid(left);
            var r = uuid(right);
            return l == null || r == null ? null : l.equals(r);
        }
        if (left instanceof String l && right instanceof String r) {
            if (l.equals(r)) return Boolean.TRUE;
            // Whether these differ depends on the database collation.
            return l.strip().equalsIgnoreCase(r.strip()) ? null : Boolean.FALSE;
        }
        return left.getClass() == right.getClass() ? left.equals(right) : null;
    }

    private static Object typed(String text, Object other) {
        if (other instanceof Constant || other instanceof String || other instanceof UUID) return text;
        if (other instanceof Boolean) return asBoolean(text);
        if (other instanceof Number) {
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException notNumeric) {
                return null;
            }
        }
        return null;
    }

    private static UUID uuid(Object value) {
        if (value instanceof UUID u) return u;
        try {
            return value instanceof String s && s.length() == 36 ? UUID.fromString(s) : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
