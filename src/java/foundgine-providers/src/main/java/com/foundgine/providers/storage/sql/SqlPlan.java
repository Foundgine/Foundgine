package com.foundgine.providers.storage.sql;

import com.foundgine.core.execution.ProviderPlan;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Physical SQL representation of a provider-independent execution plan. */
public final class SqlPlan extends ProviderPlan {
    private final String commandText;
    private final List<SqlColumnBinding> columns;
    private final List<SqlParameterBinding> parameters;
    private final SqlPaginationPlan pagination;
    private final List<SqlAuthorizationPredicate> authorization;
    private final com.foundgine.core.execution.ExecutionManifest manifest;
    private final String integritySeal;
    /** Set only by {@link SqlCompiler}; a plan built through a public constructor never has one. */
    private String compilerSeal;

    /** Refusal code for a plan the Foundgine SQL compiler did not produce. C# uses the same value. */
    public static final String NOT_COMPILED = "sql.plan.not-compiled";

    /** Refusal code for a compiled plan that changed afterwards. C# uses the same value. */
    public static final String ALTERED = "sql.plan.altered";

    public SqlPlan(
            String commandText,
            List<SqlColumnBinding> columns,
            List<SqlParameterBinding> parameters,
            SqlPaginationPlan pagination,
            List<SqlAuthorizationPredicate> authorization) {
        this(commandText, columns, parameters, pagination, authorization, null);
    }

    public SqlPlan(
            String commandText,
            List<SqlColumnBinding> columns,
            List<SqlParameterBinding> parameters,
            SqlPaginationPlan pagination,
            List<SqlAuthorizationPredicate> authorization,
            com.foundgine.core.execution.ExecutionManifest manifest) {
        super("sql");
        if (commandText == null) throw new NullPointerException("commandText");
        if (columns == null) throw new NullPointerException("columns");
        this.commandText = commandText;
        this.columns = List.copyOf(columns);
        this.parameters = parameters == null ? List.of() : List.copyOf(parameters);
        this.pagination = pagination;
        this.authorization = authorization == null ? List.of() : List.copyOf(authorization);
        this.manifest = manifest;
        this.integritySeal = computeIntegritySeal();
    }

    public SqlPlan(String commandText, List<SqlColumnBinding> columns) {
        this(commandText, columns, null, null, null);
    }

    public String commandText() {
        return commandText;
    }

    public List<SqlColumnBinding> columns() {
        return columns;
    }

    public List<SqlParameterBinding> parameters() {
        return parameters;
    }

    public List<SqlParameterBinding> effectiveParameters() {
        return parameters;
    }

    public SqlPaginationPlan pagination() {
        return pagination;
    }

    public List<SqlAuthorizationPredicate> authorization() {
        return authorization;
    }

    public com.foundgine.core.execution.ExecutionManifest manifest() {
        return manifest;
    }

    /** Records that the Foundgine SQL compiler produced this plan. Package-private: only the compiler calls it. */
    SqlPlan markCompiled() {
        compilerSeal = integritySeal;
        return this;
    }

    /**
     * Empty for a plan the Foundgine SQL compiler produced and nothing changed afterwards; otherwise the reason,
     * starting with {@link #NOT_COMPILED} or {@link #ALTERED}. This shows where the plan came from. It does not
     * show that the compiler's SQL is correct.
     */
    public java.util.Optional<String> originViolation() {
        if (compilerSeal == null)
            return java.util.Optional.of(
                    NOT_COMPILED + ": the SQL plan was not produced by the Foundgine SQL compiler.");
        return compilerSeal.equals(computeIntegritySeal())
                ? java.util.Optional.empty()
                : java.util.Optional.of(ALTERED + ": the SQL plan was changed after compilation.");
    }

    /** Refuses a plan that {@link #originViolation()} does not accept. Executors call this. */
    public void ensureCompilerProduced() {
        originViolation().ifPresent(violation -> {
            throw new IllegalStateException(violation);
        });
    }

    /** Rejects SQL or execution-metadata changes made after compilation. */
    public void ensureIntegrity() {
        if (!MessageDigest.isEqual(
                integritySeal.getBytes(StandardCharsets.US_ASCII),
                computeIntegritySeal().getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalStateException(
                    "The SQL provider plan was modified after compilation; dispatch was rejected.");
        }
    }

    private String computeIntegritySeal() {
        StringBuilder canonical = new StringBuilder("foundgine-sql-plan-v1\n")
                .append(commandText).append('\n')
                .append("MANIFEST|").append(manifest == null ? "<missing>" : manifest.fingerprint()).append('\n');
        for (var c : columns) {
            canonical.append("C|").append(c.resultName()).append('|').append(c.entityId().value())
                    .append('|').append(c.fieldId().value()).append('|').append(c.columnName())
                    .append('|').append(c.nodeId()).append('|').append(c.isCursor()).append('\n');
        }
        for (var p : parameters) {
            canonical.append("P|").append(p.name()).append('|').append(stable(p.value())).append('|')
                    .append(stable(p.source())).append('|').append(stable(p.contextPath())).append('|')
                    .append(p.clrType() == null ? "<null>" : p.clrType().getName()).append('\n');
        }
        if (pagination != null) {
            canonical.append("PAGE|").append(pagination.first()).append('|')
                    .append(stable(pagination.after())).append('\n');
            for (var c : pagination.cursorValues()) {
                canonical.append("CURSOR|").append(c.resultName()).append('|')
                        .append(c.entityId().value()).append('|').append(c.fieldId().value()).append('|')
                        .append(c.clrType().getName()).append('|').append(c.direction()).append('\n');
            }
        }
        for (var a : authorization)
            canonical.append("AUTH|").append(a.nodeId()).append('|').append(a.predicate()).append('\n');
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }

    /**
     * A length-prefixed form of a value by content, so changing an element of an array or collection changes the seal
     * and adjacent values cannot run into each other. Other objects are compared by their string form.
     */
    private static String stable(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value) {
        if (value == null) {
            out.append("n;");
        } else if (value.getClass().isArray()) {
            out.append(value.getClass().getName()).append('[');
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) write(out, java.lang.reflect.Array.get(value, i));
            out.append(']');
        } else if (value instanceof java.util.Map<?, ?> map) {
            out.append('{');
            map.forEach((k, v) -> {
                write(out, k);
                write(out, v);
            });
            out.append('}');
        } else if (value instanceof java.util.Collection<?> items) {
            out.append('(');
            for (Object item : items) write(out, item);
            out.append(')');
        } else {
            String text = value.toString();
            out.append(value.getClass().getName()).append(':').append(text.length()).append(':').append(text);
        }
    }
}
