package com.foundgine.federation.sync;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * One database transaction on a plain JDBC {@link Connection}. Closing without {@link #commit()} rolls back, so an exception anywhere
 * in a unit leaves nothing behind. The transport offset is committed only after {@link #commit()} returned.
 */
public final class Unit implements AutoCloseable {
    private final Connection connection;
    private final boolean previousAutoCommit;
    private boolean open = true;

    public Unit(Connection connection) {
        this.connection = connection;
        try {
            previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot begin a transaction: " + e.getMessage(), e);
        }
    }

    private PreparedStatement prepare(String sql, Sql.Args args) throws SQLException {
        var statement = connection.prepareStatement(sql);
        if (args != null) for (int i = 0; i < args.values().size(); i++) statement.setObject(i + 1, args.values().get(i));
        return statement;
    }

    public int exec(String sql) { return exec(sql, null); }

    public int exec(String sql, Sql.Args args) {
        try (var statement = prepare(sql, args)) {
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public List<Object[]> query(String sql) { return query(sql, null); }

    public List<Object[]> query(String sql, Sql.Args args) {
        try (var statement = prepare(sql, args); var rs = statement.executeQuery()) {
            var rows = new ArrayList<Object[]>();
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                var row = new Object[columns];
                for (int i = 0; i < columns; i++) row[i] = rs.getObject(i + 1);
                rows.add(row);
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public Object[] one(String sql, Sql.Args args) {
        var rows = query(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void commit() {
        try {
            connection.commit();
            open = false;
            connection.setAutoCommit(previousAutoCommit);
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        if (!open) return;
        open = false;
        try {
            connection.rollback();
            connection.setAutoCommit(previousAutoCommit);
        } catch (SQLException ignored) {
            // connection already broken: the server rolls back
        }
    }
}
