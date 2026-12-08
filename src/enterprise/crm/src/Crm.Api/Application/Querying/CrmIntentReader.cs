using Crm.Api.Domain;
using Foundgine.Providers.Aot;
using Microsoft.EntityFrameworkCore;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Query;
using Foundgine.Runtime.Authorization;
using PlanningSemantic = Foundgine.Core.Semantic.Planning;
using Foundgine.Providers.EntityFrameworkCore;

namespace Crm.Api.Application.Querying;

/// <summary>
/// Runs a parsed <see cref="CrmIntentSpec"/> through <see cref="FoundgineEfReader"/> for an explicit tenant.
/// Unlike <see cref="CrmReader"/> the tenant is a parameter (it comes from the activity request), not the HTTP principal,
/// because a Temporal activity has no request. The tenant condition is always the first filter and the grammar does not
/// allow a caller-supplied TenantId filter, so a fragment cannot widen or change the scope. No SQL is built here.
/// </summary>
public sealed record CrmCustomerCandidate(int CustomerId, string Name, string Email);

public sealed class CrmIntentReader(
    FoundgineDbContext db, PlanningSemantic.Planner planner, SemanticContractSnapshot contract, EfCorePlanCompiler compiler,
    IFoundgineRepository<Customer> customers)
{
    public async Task<(int Count, IReadOnlyList<IReadOnlyDictionary<string, object?>> Rows)> ReadAsync(
        string tenantId, CrmIntentSpec spec, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(tenantId)) throw new UnauthorizedAccessException("A tenant is required.");

        var entity = EntityId.Create(spec.Entity);
        // The Temporal integration's own policy (role crm-orchestrator, tenant from the request), not the host policy.
        var integration = CrmIntegrationPolicies.Temporal(tenantId);
        var reader = new FoundgineEfReader(db, planner, new SemanticAuthorizer(integration.Policy), contract, compiler);
        var query = reader.From(entity).Select(spec.Select.ToArray()).WhereEq("TenantId", tenantId);
        foreach (var (field, value) in spec.Where)
            query = value is object[] many ? query.WhereIn(field, many) : query.WhereEq(field, value);
        foreach (var o in spec.OrderBy)
            query = query.OrderBy(o.Field, o.Descending ? SemanticSortDirection.Desc : SemanticSortDirection.Asc);
        query = query.Take(spec.Take);

        var result = await reader.ReadAsync(query.Build(), ct, integration.Context);

        // Row.Values keeps provider-facing names (possibly column names); Cells are keyed by semantic field. Prefer cells
        // so the output always uses the semantic names plans bind to, falling back to Values by name.
        var ids = spec.Select.Select(n => (Name: n, Id: FieldId.Create(spec.Entity, n))).ToArray();
        var rows = result.Rows.Select(r =>
        {
            var row = new Dictionary<string, object?>(StringComparer.Ordinal);
            foreach (var (name, id) in ids)
            {
                var cell = r.EffectiveCells.Where(c => c.Key.FieldId == id).Select(c => (true, c.Value)).FirstOrDefault();
                row[name] = cell.Item1 ? Json(cell.Value)
                    : r.Values.TryGetValue(name, out var v) ? Json(v) : null;
            }
            return (IReadOnlyDictionary<string, object?>)row;
        }).ToArray();
        return (rows.Length, rows);
    }


    /// <summary>
    /// Resolves a model-grounded customer phrase against real CRM rows. Tenant scope is mandatory and is
    /// applied before the partial name/email match; only the small candidate projection leaves the CRM activity.
    /// </summary>
    public async Task<IReadOnlyList<CrmCustomerCandidate>> SearchCustomersAsync(
        string tenantId, string phrase, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(tenantId))
            throw new UnauthorizedAccessException("A tenant is required.");
        if (string.IsNullOrWhiteSpace(phrase) || phrase.Trim().Length > 200)
            return [];
        var escaped = phrase.Trim().Replace("\\\\", "\\\\\\\\").Replace("%", "\\\\%")
            .Replace("_", "\\\\_").Replace("[", "\\\\[");
        var pattern = $"%{escaped}%";
        return await customers.Query().AsNoTracking()
            .Where(c => c.TenantId == tenantId &&
                        (EF.Functions.Like(c.Name, pattern, "\\\\") ||
                         EF.Functions.Like(c.Email, pattern, "\\\\")))
            .OrderBy(c => c.Name).ThenBy(c => c.Id)
            .Take(21)
            .Select(c => new CrmCustomerCandidate(c.Id, c.Name, c.Email))
            .ToListAsync(ct);
    }

    private static object? Json(object? v) => v switch
    {
        DateTime d => d.ToString("O"),
        DateTimeOffset d => d.ToString("O"),
        _ => v
    };
}
