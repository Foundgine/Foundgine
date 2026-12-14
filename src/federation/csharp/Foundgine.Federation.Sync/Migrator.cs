// UNCOMPILED: written without a .NET SDK in the sandbox. Port of store.py migrate().
using System.Data.Common;
using System.Security.Cryptography;
using System.Text;

namespace Foundgine.Federation.Sync;

/// <summary>Applies the generated migrations (codegen/output/&lt;set&gt;/sync/db/&lt;service&gt;/V*.sql) once, checksummed.</summary>
public static class Migrator
{
    public const string History = "foundgine_schema_history";

    public static List<string> Migrate(DbConnection connection, SyncPlan plan, string serviceId)
    {
        plan.Service(serviceId);
        var directory = System.IO.Path.Combine(plan.GeneratedDirectory, "db", serviceId);
        var applied = new List<string>();
        using var unit = new Unit(connection);
        unit.Exec($"CREATE TABLE IF NOT EXISTS public.{History} (script varchar(255) PRIMARY KEY, checksum char(64) NOT NULL, " +
                  "plan_fingerprint char(64) NOT NULL, applied_at timestamptz NOT NULL DEFAULT now())");
        var lockArgs = new Args();
        unit.Exec($"SELECT pg_advisory_xact_lock(hashtext({lockArgs.Add(History)}))", lockArgs);
        foreach (var script in Directory.GetFiles(directory, "V*.sql").OrderBy(p => Number(System.IO.Path.GetFileName(p))))
        {
            var name = System.IO.Path.GetFileName(script);
            var text = File.ReadAllText(script, Encoding.UTF8);
            var checksum = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();
            var select = new Args();
            var row = unit.One($"SELECT checksum FROM public.{History} WHERE script = {select.Add(name)}", select);
            if (row is not null)
            {
                if ((string)row[0]! != checksum)
                    throw new InvalidOperationException($"{serviceId}: applied migration {name} was changed (checksum mismatch); add a new V<n> migration instead");
                continue;
            }
            unit.Exec(text);
            var insert = new Args();
            unit.Exec($"INSERT INTO public.{History} (script, checksum, plan_fingerprint) VALUES ({insert.Add(name)}, {insert.Add(checksum)}, {insert.Add(plan.Fingerprint)})", insert);
            applied.Add(name);
        }
        unit.Commit();
        return applied;
    }

    private static int Number(string fileName) => int.Parse(fileName[1..fileName.IndexOf("__", StringComparison.Ordinal)]);
}
