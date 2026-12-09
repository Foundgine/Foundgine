using System.Security.Cryptography;
using System.Text;
using Npgsql;

namespace Foundgine.Providers.Kafka;

/// <summary>
/// Stale-event guard for the sink role. Kafka delivers at least once, so after a task restart the sink replays recent events;
/// a BEFORE UPDATE trigger makes the sink role skip any update whose version is not newer than the stored row, so replays and
/// reordering never overwrite newer data. The trigger does nothing for any other role, so local writes are unaffected.
/// Consequence: the version column must increase on every change. A delete event has no version to compare, so it is applied
/// in order and is not guarded.
/// </summary>
public static class FoundgineCdcVersionGuard
{
    public static string FunctionName(FoundgineCdcEntityMapping mapping)
    {
        var hash = SHA256.HashData(Encoding.UTF8.GetBytes($"{mapping.EffectiveTargetSchema}.{mapping.EffectiveTargetTable}"));
        return "foundgine_sync_guard_" + Convert.ToHexString(hash, 0, 6).ToLowerInvariant();
    }

    /// <summary>Idempotent DDL: function plus trigger on the target table (the table itself must already exist).</summary>
    public static string BuildSql(FoundgineCdcEntityMapping mapping, string guardRole)
    {
        ArgumentNullException.ThrowIfNull(mapping);
        mapping.Validate();
        FoundgineSyncSql.RequireIdentifier(guardRole, nameof(guardRole));
        var schema = FoundgineSyncSql.Quote(mapping.EffectiveTargetSchema);
        var table = $"{schema}.{FoundgineSyncSql.Quote(mapping.EffectiveTargetTable)}";
        var function = $"{schema}.{FoundgineSyncSql.Quote(FunctionName(mapping))}";
        var version = FoundgineSyncSql.Quote(mapping.VersionColumn);
        return $$"""
            CREATE OR REPLACE FUNCTION {{function}}() RETURNS trigger LANGUAGE plpgsql AS $guard$
            BEGIN
                IF current_user = '{{guardRole}}' AND NEW.{{version}} <= OLD.{{version}} THEN
                    RETURN NULL;
                END IF;
                RETURN NEW;
            END
            $guard$;
            DROP TRIGGER IF EXISTS foundgine_sync_guard ON {{table}};
            CREATE TRIGGER foundgine_sync_guard BEFORE UPDATE ON {{table}}
                FOR EACH ROW EXECUTE FUNCTION {{function}}();
            """;
    }

    public static async Task ApplyAsync(
        NpgsqlDataSource dataSource, IEnumerable<FoundgineCdcEntityMapping> mappings, string guardRole,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(dataSource);
        ArgumentNullException.ThrowIfNull(mappings);
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken).ConfigureAwait(false);
        foreach (var mapping in mappings)
        {
            await using var command = new NpgsqlCommand(BuildSql(mapping, guardRole), connection);
            await command.ExecuteNonQueryAsync(cancellationToken).ConfigureAwait(false);
        }
    }
}
