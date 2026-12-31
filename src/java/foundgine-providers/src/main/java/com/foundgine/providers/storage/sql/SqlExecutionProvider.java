package com.foundgine.providers.storage.sql;

import com.foundgine.core.execution.*;
import com.foundgine.providers.storage.sql.query.CursorCodec;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Executes an already-compiled SQL plan against a JDBC connection.
 *
 * <p>The provider deliberately owns execution only: compilation remains in {@link SqlCompiler}.
 * Connection opening, caller transaction participation, runtime authorization-context binding,
 * cancellation and result materialization happen here at the physical provider boundary.
 */
public final class SqlExecutionProvider implements IExecutionProvider {
    private final Connection connection;
    private final Transaction transaction;
    private final boolean ownsTransaction;

    /** Optional statement hook retained for compatibility with existing callers. */
    public interface Transaction {
        void apply(Statement statement) throws SQLException;
    }

    /** Uses the caller's current JDBC transaction and does not commit/rollback it. */
    public SqlExecutionProvider(Connection connection) {
        this(connection, null, false);
    }

    /**
     * Compatibility constructor for callers that need to configure a statement before execution.
     * The provider does not infer transaction ownership from this callback.
     */
    public SqlExecutionProvider(Connection connection, Transaction transaction) {
        this(connection, transaction, false);
    }

    /**
     * Explicit transaction-ownership constructor. When ownership is true and the connection is
     * currently in auto-commit mode, the provider starts and owns a transaction for the execution.
     * Existing caller transactions are never committed or rolled back by this provider.
     */
    public SqlExecutionProvider(
            Connection connection, Transaction transaction, boolean ownsTransaction) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.transaction = transaction;
        this.ownsTransaction = ownsTransaction;
    }

    @Override
    public CompletionStage<ExecutionResult> executeAsync(
            ProviderPlan plan, ExecutionContext context, CancellationToken token) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(token, "token");
        if (!(plan instanceof SqlPlan sqlPlan)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("The SQL provider requires a SqlPlan."));
        }
        if (sqlPlan.manifest() == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("The SQL provider refuses to execute a plan without an execution manifest."));
        }
        if (sqlPlan.authorizationBinding() == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException(
                            "The SQL provider refuses to execute a provider plan without"
                                    + " authorization provenance."));
        }
        try {
            sqlPlan.ensureCompilerProduced();
        } catch (RuntimeException integrityFailure) {
            return CompletableFuture.failedFuture(integrityFailure);
        }

        try {
            token.throwIfCancellationRequested();
            context.ensureWithinDeadline();
            long start = System.nanoTime();
            if (connection.isClosed()) {
                return CompletableFuture.failedFuture(
                        new SQLException("The JDBC connection is closed."));
            }

            boolean originalAutoCommit = connection.getAutoCommit();
            boolean startedTransaction = false;
            if (ownsTransaction && originalAutoCommit) {
                connection.setAutoCommit(false);
                startedTransaction = true;
            }

            try {
                return executeStatement(
                        sqlPlan, context, token, start, startedTransaction, originalAutoCommit);
            } catch (Throwable failure) {
                if (startedTransaction) rollbackQuietly();
                if (startedTransaction) restoreAutoCommit(originalAutoCommit);
                return CompletableFuture.failedFuture(failure);
            }
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    private CompletionStage<ExecutionResult> executeStatement(
            SqlPlan sqlPlan,
            ExecutionContext context,
            CancellationToken token,
            long start,
            boolean startedTransaction,
            boolean originalAutoCommit)
            throws Exception {
        var jdbc = JdbcSqlPlaceholderRewriter.rewriteOrdered(sqlPlan.commandText());
        try (PreparedStatement statement = connection.prepareStatement(jdbc.sql())) {
            if (transaction != null) transaction.apply(statement);

            AutoCloseable cancellationRegistration =
                    token.register(
                            () -> {
                                try {
                                    statement.cancel();
                                } catch (SQLException ignored) {
                                    // Best effort: cancellation remains observable through the
                                    // token.
                                }
                            });

            try (cancellationRegistration) {
                bindParameters(statement, jdbc.placeholderNames(), sqlPlan, context, token);
                token.throwIfCancellationRequested();
                try (ResultSet rs = statement.executeQuery()) {
                    ResultSetMetaData metadata = rs.getMetaData();
                    List<String> actualNames = new ArrayList<>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) {
                        String name = metadata.getColumnLabel(i);
                        if (name == null || name.isEmpty()) name = metadata.getColumnName(i);
                        actualNames.add(name);
                    }
                    validateResultShape(
                            sqlPlan.columns().stream().map(SqlColumnBinding::resultName).toList(),
                            actualNames);
                    List<ExecutionRow> rows = readRows(rs, sqlPlan, token);
                    ExecutionPageInfo pageInfo = buildPageInfo(rows, sqlPlan, context);
                    token.throwIfCancellationRequested();

                    if (startedTransaction) connection.commit();

                    long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
                    List<Integer> nodes =
                            sqlPlan.authorization().stream()
                                    .map(SqlAuthorizationPredicate::nodeId)
                                    .toList();
                    String fingerprint =
                            ExecutionEvidenceFactory.hash(buildPlanFingerprint(sqlPlan));
                    ExecutionEvidence evidence =
                            ExecutionEvidenceFactory.create(
                                    "sql",
                                    fingerprint,
                                    nodes,
                                    rows.size(),
                                    elapsed,
                                    sqlPlan.commandText());
                    return CompletableFuture.completedFuture(
                            new ExecutionResult(rows, pageInfo, evidence, null));
                }
            } finally {
                if (startedTransaction) restoreAutoCommit(originalAutoCommit);
            }
        } catch (Throwable failure) {
            if (startedTransaction) rollbackQuietly();
            if (startedTransaction) restoreAutoCommit(originalAutoCommit);
            throw failure;
        }
    }

    /** Enforces the declared projection before any JDBC row is materialized. */
    static void validateResultShape(List<String> expectedNames, List<String> actualNames) {
        if (expectedNames.stream().anyMatch(n -> n == null || n.isBlank())
                || actualNames.stream().anyMatch(n -> n == null || n.isBlank())) {
            throw new IllegalStateException("SQL result columns must have non-empty aliases.");
        }
        if (new HashSet<>(expectedNames).size() != expectedNames.size()) {
            throw new IllegalStateException("The authorized SQL projection contains duplicate result aliases.");
        }
        if (new HashSet<>(actualNames).size() != actualNames.size()) {
            throw new IllegalStateException("The SQL result contains duplicate column aliases; materialization was rejected.");
        }
        Set<String> expected = new LinkedHashSet<>(expectedNames);
        Set<String> actual = new LinkedHashSet<>(actualNames);
        if (!expected.equals(actual)) {
            Set<String> unexpected = new LinkedHashSet<>(actual);
            unexpected.removeAll(expected);
            Set<String> missing = new LinkedHashSet<>(expected);
            missing.removeAll(actual);
            throw new IllegalStateException(
                    "SQL result shape does not match the authorized projection. Unexpected="
                            + unexpected + "; Missing=" + missing + ".");
        }
    }

    private static void bindParameters(
            PreparedStatement statement,
            List<String> placeholderNames,
            SqlPlan plan,
            ExecutionContext context,
            CancellationToken token)
            throws SQLException {
        int index = 1;
        Map<String, SqlParameterBinding> byName = new HashMap<>();
        for (SqlParameterBinding binding : plan.effectiveParameters()) {
            if (byName.put(binding.name(), binding) != null)
                throw new IllegalStateException(
                        "Duplicate SQL parameter '" + binding.name() + "'; dispatch was rejected.");
        }
        // Bind by placeholder name in the order the marks appear: list order can differ from it.
        for (String name : placeholderNames) {
            token.throwIfCancellationRequested();
            SqlParameterBinding binding = byName.get(name);
            if (binding == null)
                throw new IllegalStateException("No binding for SQL parameter '" + name + "'.");
            Object value = binding.value();
            if (binding.contextPath() != null) {
                if (!context.effectiveValues().containsKey(binding.contextPath())) {
                    throw new IllegalStateException(
                            "Execution context does not contain authorization value '"
                                    + binding.contextPath()
                                    + "'.");
                }
                value = context.effectiveValues().get(binding.contextPath());
                if (ExecutionContextKeys.PAGINATION_LIMIT.equals(binding.contextPath())
                        && plan.pagination() != null
                        && value instanceof Number n) {
                    value = n.intValue() + 1;
                }
            }
            if (value == null) statement.setObject(index, null);
            else statement.setObject(index, value);
            index++;
        }
    }

    private static List<ExecutionRow> readRows(ResultSet rs, SqlPlan plan, CancellationToken token)
            throws SQLException {
        List<ExecutionRow> rows = new ArrayList<>();
        Map<String, SqlColumnBinding> bindings = new HashMap<>();
        for (SqlColumnBinding b : plan.columns()) bindings.put(b.resultName(), b);
        ResultSetMetaData meta = rs.getMetaData();
        while (rs.next()) {
            token.throwIfCancellationRequested();
            Map<String, Object> values = new LinkedHashMap<>();
            Map<ExecutionCellKey, Object> cells = new LinkedHashMap<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                String name = meta.getColumnLabel(i);
                if (name == null || name.isEmpty()) name = meta.getColumnName(i);
                Object value = rs.getObject(i);
                values.put(name, value);
                SqlColumnBinding b = bindings.get(name);
                if (b != null) {
                    cells.put(new ExecutionCellKey(b.nodeId(), b.entityId(), b.fieldId()), value);
                }
            }
            rows.add(new ExecutionRow(values, cells));
        }
        return rows;
    }

    private static ExecutionPageInfo buildPageInfo(
            List<ExecutionRow> rows, SqlPlan plan, ExecutionContext context) {
        if (plan.pagination() == null) return null;
        var paging = plan.pagination();
        int first = paging.first();
        Object limit = context.effectiveValues().get(ExecutionContextKeys.PAGINATION_LIMIT);
        if (limit instanceof Number n) first = n.intValue();
        boolean hasCursor = paging.after() != null;
        Object cursor = context.effectiveValues().get(ExecutionContextKeys.PAGINATION_HAS_CURSOR);
        if (cursor instanceof Boolean b) hasCursor = b;

        boolean hasNext = rows.size() > first;
        if (hasNext) rows.remove(rows.size() - 1);
        if (rows.isEmpty()) return new ExecutionPageInfo(null, null, hasNext, hasCursor);

        String start = encodeCursor(rows.get(0), paging.cursorValues());
        String end = encodeCursor(rows.get(rows.size() - 1), paging.cursorValues());
        return new ExecutionPageInfo(start, end, hasNext, hasCursor);
    }

    private static String encodeCursor(ExecutionRow row, List<SqlCursorBinding> bindings) {
        List<Object> values = new ArrayList<>();
        for (var b : bindings) {
            Object value = row.values().get(b.resultName());
            if (value == null) {
                throw new IllegalStateException(
                        "Cursor ordering fields cannot contain null values.");
            }
            values.add(value);
        }
        return CursorCodec.encode(values);
    }

    private static String buildPlanFingerprint(SqlPlan p) {
        String cols =
                p.columns().stream()
                        .map(
                                x ->
                                        x.resultName()
                                                + "|"
                                                + x.entityId().value()
                                                + "|"
                                                + x.fieldId().value()
                                                + "|"
                                                + x.columnName()
                                                + "|"
                                                + x.nodeId()
                                                + "|"
                                                + x.isCursor())
                        .sorted()
                        .reduce("", (a, b) -> a + ";" + b);
        String auth =
                p.authorization().stream()
                        .map(x -> x.nodeId() + "|" + x.predicate())
                        .sorted()
                        .reduce("", (a, b) -> a + ";" + b);
        return p.commandText() + "|" + cols + "|" + auth;
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
        }
    }

    private void restoreAutoCommit(boolean original) {
        try {
            connection.setAutoCommit(original);
        } catch (SQLException ignored) {
        }
    }
}
