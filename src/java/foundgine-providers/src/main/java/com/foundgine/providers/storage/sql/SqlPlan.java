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

    private static String stable(Object value) {
        if (value == null) return "<null>";
        if (value instanceof byte[] bytes) return java.util.HexFormat.of().formatHex(bytes);
        return value.getClass().getName() + ":" + value;
    }
}
