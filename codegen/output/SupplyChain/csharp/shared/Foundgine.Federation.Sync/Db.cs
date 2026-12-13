using System.Data;
using System.Data.Common;

namespace Foundgine.Federation.Sync;

public static class Sql
{
    /// <summary>Quotes an identifier. The plan only holds validated lowercase names (the generator checks them); quoting is defence in depth.</summary>
    public static string Q(string identifier) => "\"" + identifier.Replace("\"", "\"\"") + "\"";

    public static string Q(string schema, string table) => $"{Q(schema)}.{Q(table)}";
}

/// <summary>Named parameters p0, p1... of one statement; <see cref="Add"/> returns the placeholder (optionally cast) to put in the SQL.</summary>
public sealed class Args
{
    private readonly List<(string Name, object? Value)> items = [];

    public IReadOnlyList<(string Name, object? Value)> Items => items;

    public string Add(object? value, string? cast = null)
    {
        var name = "p" + items.Count;
        items.Add((name, value));
        return cast is null ? "@" + name : $"CAST(@{name} AS {cast})";
    }
}

/// <summary>
/// One database transaction on a provider-neutral <see cref="DbConnection"/> (Npgsql in production). Disposing without
/// <see cref="Commit"/> rolls back, so an exception anywhere in a unit leaves nothing behind. The Kafka offset is committed only
/// after <see cref="Commit"/> returned.
/// </summary>
public sealed class Unit : IDisposable
{
    private readonly DbConnection connection;
    private DbTransaction? transaction;

    public Unit(DbConnection connection)
    {
        this.connection = connection;
        if (connection.State != ConnectionState.Open) connection.Open();
        transaction = connection.BeginTransaction();
    }

    private DbCommand Command(string sql, Args? args)
    {
        var command = connection.CreateCommand();
        command.Transaction = transaction;
        command.CommandText = sql;
        foreach (var (name, value) in args?.Items ?? [])
        {
            var parameter = command.CreateParameter();
            parameter.ParameterName = name;
            parameter.Value = value ?? DBNull.Value;
            command.Parameters.Add(parameter);
        }
        return command;
    }

    public int Exec(string sql, Args? args = null)
    {
        using var command = Command(sql, args);
        return command.ExecuteNonQuery();
    }

    public List<object?[]> Query(string sql, Args? args = null)
    {
        using var command = Command(sql, args);
        using var reader = command.ExecuteReader();
        var rows = new List<object?[]>();
        while (reader.Read())
        {
            var row = new object?[reader.FieldCount];
            for (var i = 0; i < row.Length; i++) row[i] = reader.IsDBNull(i) ? null : reader.GetValue(i);
            rows.Add(row);
        }
        return rows;
    }

    public object?[]? One(string sql, Args? args = null) => Query(sql, args).FirstOrDefault();

    public void Commit()
    {
        transaction!.Commit();
        transaction.Dispose();
        transaction = null;
    }

    public void Dispose()
    {
        if (transaction is null) return;
        try { transaction.Rollback(); } catch (Exception) { /* connection already broken: the server rolls back */ }
        transaction.Dispose();
        transaction = null;
    }
}
