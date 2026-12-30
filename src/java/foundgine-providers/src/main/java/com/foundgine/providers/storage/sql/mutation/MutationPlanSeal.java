package com.foundgine.providers.storage.sql.mutation;

import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.execution.mutation.MutationNotAppliedException;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * A digest of what a compiled plan sends to the database and checks before doing so. Executors recompute it, so a plan
 * changed after compilation (such as an array inside a parameter) is not run. It detects accidental or careless
 * changes; it is not a signature. Objects other than collections are compared by their string form.
 */
final class MutationPlanSeal {
    private MutationPlanSeal() {}

    static String of(Object... parts) {
        var text = new StringBuilder();
        for (var part : parts) write(text, part);
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static void require(String seal, String actual) {
        if (!actual.equals(seal))
            throw new MutationNotAppliedException(
                    "The mutation plan does not match its seal, so it was not executed.");
    }

    private static void write(StringBuilder text, Object value) {
        if (value == null) {
            text.append("n;");
        } else if (value instanceof String s) {
            // Length-prefixed, so adjacent values cannot run into each other.
            text.append('s').append(s.length()).append(':').append(s);
        } else if (value instanceof Class<?> type) {
            write(text, type.getName());
        } else if (value instanceof SqlParameterBinding p) {
            writeAll(
                    text,
                    p.name(),
                    p.value(),
                    p.source() == null ? null : p.source().toString(),
                    p.contextPath(),
                    p.clrType());
        } else if (value instanceof NewValueCheck c) {
            writeAll(
                    text,
                    c.entity(),
                    c.rule(),
                    c.insert(),
                    new TreeSet<>(c.assigned()),
                    new TreeMap<>(c.literals()));
        } else if (value instanceof AuthorizationPredicate a) {
            writeAll(text, a.kind().name(), a.name(), a.value(), a.left(), a.right());
        } else if (value instanceof SqlBatchedMutationPlan.GroupMeta g) {
            var types = new TreeMap<String, Object>();
            g.returnedFieldTypes().forEach((field, type) -> types.put(field.toString(), type));
            writeAll(text, g.groupId(), g.ordinalAddressable(), g.operationIndexes(), types);
        } else if (value instanceof Map<?, ?> map) {
            text.append('{');
            map.forEach((k, v) -> writeAll(text, k, v));
            text.append('}');
        } else if (value instanceof Iterable<?> items) {
            text.append('[');
            for (var item : items) write(text, item);
            text.append(']');
        } else if (value.getClass().isArray()) {
            text.append('[');
            for (int i = 0; i < Array.getLength(value); i++) write(text, Array.get(value, i));
            text.append(']');
        } else if (value instanceof java.util.Date date) {
            // toString() drops the milliseconds.
            write(text, date.getClass().getName());
            write(text, Long.toString(date.getTime()));
        } else {
            write(text, value.getClass().getName());
            write(text, value.toString());
        }
    }

    private static void writeAll(StringBuilder text, Object... values) {
        text.append('(');
        for (var value : values) write(text, value);
        text.append(')');
    }
}
