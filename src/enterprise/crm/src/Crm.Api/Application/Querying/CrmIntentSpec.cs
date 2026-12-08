using System.Text.Json;
using Crm.Api.Domain;

namespace Crm.Api.Application.Querying;

/// <summary>A fragment this CRM will not run; the activity reports it as a non-retryable IntentRejected.</summary>
public sealed class CrmIntentRejectedException(string message) : Exception(message);

public sealed record CrmIntentOrder(string Field, bool Descending);

/// <summary>
/// The accepted grammar of an open-intent read fragment, and nothing else. Pure (no EF, no Foundgine), so it is testable
/// without a database. Same grammar as the ERP: <c>read</c> (entity), <c>select</c> (1..20 fields), optional <c>where</c>
/// (field to scalar, or list of scalars for IN), optional <c>orderBy</c> ([{field, direction}]), optional <c>take</c>
/// (1..200, default 100).
///
/// The host's Foundgine authorization policy is allow-all (tenant and capability checks live in application code), so the
/// field-level boundary for open intents is the fluent authorization of the <c>crm-orchestrator</c> role
/// (<c>CrmAuthorizationConfiguration</c>): <see cref="Allowed"/> is derived from it, not listed here. Audit columns
/// (CreatedBy, UpdatedBy, SubmittedBy, DecidedBy) are excluded there. TenantId is selectable but never filterable: the
/// reader always adds the tenant condition itself.
/// </summary>
public sealed record CrmIntentSpec(
    string Entity, IReadOnlyList<string> Select, IReadOnlyList<KeyValuePair<string, object>> Where,
    IReadOnlyList<CrmIntentOrder> OrderBy, int Take)
{
    public const int MaxSelect = 20, MaxWhere = 10, MaxIn = 50, MaxOrder = 3, DefaultTake = 100, MaxTake = 200;

    /// <summary>Entity to readable fields, derived from the orchestrator role's fluent grants (checked against the model by a test).</summary>
    public static IReadOnlyDictionary<string, IReadOnlySet<string>> Allowed => CrmOpenIntentBoundary.ReadableFields;

    private static readonly HashSet<string> Keys = ["read", "select", "where", "orderBy", "take"];

    public static CrmIntentSpec Parse(IReadOnlyDictionary<string, JsonElement>? intent)
    {
        if (intent is null) throw new CrmIntentRejectedException("The fragment has no intent.");
        foreach (var key in intent.Keys)
            if (!Keys.Contains(key)) throw new CrmIntentRejectedException($"Unsupported intent key '{key}'.");

        if (!intent.TryGetValue("read", out var read) || read.ValueKind != JsonValueKind.String
            || read.GetString() is not { } entity || !Allowed.TryGetValue(entity, out var readable))
            throw new CrmIntentRejectedException("read must name a readable CRM entity.");

        if (!intent.TryGetValue("select", out var select) || select.ValueKind != JsonValueKind.Array
            || select.GetArrayLength() < 1 || select.GetArrayLength() > MaxSelect)
            throw new CrmIntentRejectedException($"select must list 1 to {MaxSelect} fields.");
        var fields = select.EnumerateArray().Select(f => Field(f.ValueKind == JsonValueKind.String ? f.GetString() : null, readable, "select")).ToArray();

        var where = new List<KeyValuePair<string, object>>();
        if (intent.TryGetValue("where", out var w) && w.ValueKind != JsonValueKind.Null)
        {
            if (w.ValueKind != JsonValueKind.Object || w.EnumerateObject().Count() > MaxWhere)
                throw new CrmIntentRejectedException($"where must be an object with at most {MaxWhere} fields.");
            foreach (var p in w.EnumerateObject())
            {
                if (p.Name == "TenantId")
                    throw new CrmIntentRejectedException("The tenant is fixed by the caller and cannot be filtered.");
                var field = Field(p.Name, readable, "where");
                if (p.Value.ValueKind == JsonValueKind.Array)
                {
                    var n = p.Value.GetArrayLength();
                    if (n < 1 || n > MaxIn) throw new CrmIntentRejectedException($"A where list must hold 1 to {MaxIn} values.");
                    where.Add(new(field, p.Value.EnumerateArray().Select(Scalar).ToArray()));
                }
                else
                {
                    where.Add(new(field, Scalar(p.Value)));
                }
            }
        }

        var order = new List<CrmIntentOrder>();
        if (intent.TryGetValue("orderBy", out var o) && o.ValueKind != JsonValueKind.Null)
        {
            if (o.ValueKind != JsonValueKind.Array || o.GetArrayLength() > MaxOrder)
                throw new CrmIntentRejectedException($"orderBy must be a list of at most {MaxOrder} terms.");
            foreach (var term in o.EnumerateArray())
            {
                if (term.ValueKind != JsonValueKind.Object
                    || term.EnumerateObject().Any(p => p.Name is not ("field" or "direction"))
                    || !term.TryGetProperty("field", out var f))
                    throw new CrmIntentRejectedException("Each orderBy term is {field, direction}.");
                var dir = term.TryGetProperty("direction", out var d) && d.ValueKind == JsonValueKind.String
                    ? d.GetString()!.ToLowerInvariant() : "asc";
                if (dir is not ("asc" or "desc")) throw new CrmIntentRejectedException("direction must be asc or desc.");
                order.Add(new CrmIntentOrder(Field(f.ValueKind == JsonValueKind.String ? f.GetString() : null, readable, "orderBy"), dir == "desc"));
            }
        }

        var take = DefaultTake;
        if (intent.TryGetValue("take", out var t) && t.ValueKind != JsonValueKind.Null)
        {
            if (t.ValueKind != JsonValueKind.Number || !t.TryGetInt32(out take) || take < 1 || take > MaxTake)
                throw new CrmIntentRejectedException($"take must be an integer from 1 to {MaxTake}.");
        }
        return new CrmIntentSpec(entity, fields, where, order, take);
    }

    private static string Field(string? name, IReadOnlySet<string> readable, string where) =>
        name is not null && readable.Contains(name)
            ? name
            : throw new CrmIntentRejectedException($"Unknown or unreadable field in {where}.");

    /// <summary>JSON scalar to a CLR value. Integers become int when they fit (CRM ids are int), then long; fractions decimal.</summary>
    private static object Scalar(JsonElement v) => v.ValueKind switch
    {
        JsonValueKind.String => v.GetString()!,
        JsonValueKind.True => true,
        JsonValueKind.False => false,
        JsonValueKind.Number when v.TryGetInt32(out var i) => i,
        JsonValueKind.Number when v.TryGetInt64(out var l) => l,
        JsonValueKind.Number when v.TryGetDecimal(out var m) => m,
        _ => throw new CrmIntentRejectedException("where values must be strings, numbers or booleans.")
    };
}
