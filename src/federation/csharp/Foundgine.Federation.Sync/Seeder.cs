// UNCOMPILED: written without a .NET SDK in the sandbox. Port of store.py seed().
using System.Data.Common;
using System.Text.Json.Nodes;
using Foundgine.Federation;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Writes the domain's demo rows through the owner write path, so each produces an event. domains/&lt;domain&gt;/data.yaml is tenant
/// dev-tenant and data.&lt;tenant&gt;.yaml another tenant; <c>tenants</c> narrows the seed to some of them.
/// </summary>
public static class Seeder
{
    public static int Seed(SyncPlan plan, string serviceId, DbConnection connection, string instance, string definitions, IReadOnlyCollection<string>? tenants = null)
    {
        var service = plan.Service(serviceId);
        if (service.StrOrNull("domain") is not { Length: > 0 } domain) return 0;
        var store = new OwnerStore(plan, serviceId, connection, instance);
        var written = 0;
        foreach (var (tenant, file) in Tenancy.DataFiles(System.IO.Path.Combine(definitions, "domains", domain)))
        {
            if (tenants is not null && !tenants.Contains(tenant)) continue;
            var root = Yaml.Parse(File.ReadAllText(file)) as Dictionary<string, object?>;
            var rows = root?.GetValueOrDefault("data") as Dictionary<string, object?> ?? [];
            foreach (var table in service["tables"].Objects()) // plan order: referenced tables first within a service
                foreach (var item in rows.GetValueOrDefault(table.Str("name")) as List<object?> ?? [])
                    if (item is Dictionary<string, object?> row && store.Upsert(table.Str("model"), row, tenant: tenant) is not null)
                        written++;
        }
        return written;
    }
}
