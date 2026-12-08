using System.Text.Json;
using Crm.Api.Application.Querying;
using Crm.Api.Domain;
using Foundgine.Core.Abstractions;
using Xunit;

// Pure: no database, no host. The grammar and the field allowlist are the field-level boundary for open intents because
// the host's Foundgine authorization policy is allow-all; the allowlist is derived from the fluent grants of crm-orchestrator.
public class CrmIntentSpecTests
{
    private static Dictionary<string, JsonElement> Intent(string json) =>
        JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(json)!;

    private static CrmIntentRejectedException Rejected(string json) =>
        Assert.Throws<CrmIntentRejectedException>(() => CrmIntentSpec.Parse(Intent(json)));

    [Fact]
    public void Parses_a_full_intent()
    {
        var s = CrmIntentSpec.Parse(Intent("""
            {"read":"Quote","select":["Id","Status","ErpOrderId"],
             "where":{"CustomerId":7,"Status":["Accepted","Ordered"]},
             "orderBy":[{"field":"Id","direction":"desc"}],"take":5}
            """));
        Assert.Equal("Quote", s.Entity);
        Assert.Equal(["Id", "Status", "ErpOrderId"], s.Select);
        Assert.Equal(7, s.Where[0].Value);
        Assert.Equal(new object[] { "Accepted", "Ordered" }, Assert.IsType<object[]>(s.Where[1].Value));
        Assert.True(s.OrderBy[0].Descending);
        Assert.Equal(5, s.Take);
    }

    [Fact]
    public void Defaults_take_and_direction()
    {
        var s = CrmIntentSpec.Parse(Intent("""{"read":"Customer","select":["Id"],"orderBy":[{"field":"Id"}]}"""));
        Assert.Equal(CrmIntentSpec.DefaultTake, s.Take);
        Assert.False(s.OrderBy[0].Descending);
    }

    [Fact] public void Rejects_unknown_keys() => Rejected("""{"read":"Customer","select":["Id"],"tenantId":"other"}""");
    [Fact] public void Rejects_unknown_entity() => Rejected("""{"read":"OutboxMessage","select":["Id"]}""");
    [Fact] public void Rejects_unknown_field() => Rejected("""{"read":"Customer","select":["Id","CreatedBy"]}""");
    [Fact] public void Rejects_audit_fields_in_where() => Rejected("""{"read":"Quote","select":["Id"],"where":{"SubmittedBy":"x"}}""");
    [Fact] public void Rejects_tenant_filter() => Rejected("""{"read":"Customer","select":["Id"],"where":{"TenantId":"other"}}""");
    [Fact] public void Rejects_empty_select() => Rejected("""{"read":"Customer","select":[]}""");
    [Fact] public void Rejects_take_out_of_range() => Rejected("""{"read":"Customer","select":["Id"],"take":201}""");
    [Fact] public void Rejects_bad_direction() => Rejected("""{"read":"Customer","select":["Id"],"orderBy":[{"field":"Id","direction":"up"}]}""");
    [Fact] public void Rejects_object_where_value() => Rejected("""{"read":"Customer","select":["Id"],"where":{"Name":{"$ne":"x"}}}""");
    [Fact] public void Rejects_null_intent() => Assert.Throws<CrmIntentRejectedException>(() => CrmIntentSpec.Parse(null));

    [Fact]
    public void Allowlist_is_a_subset_of_the_semantic_model()
    {
        foreach (var (entity, fields) in CrmIntentSpec.Allowed)
        {
            Assert.True(CrmSemantics.Metadata.TryGet(EntityId.Create(entity), out var meta), $"{entity} not in model");
            var modelled = meta!.EffectiveFields.Select(f => f.Id).ToHashSet();
            foreach (var f in fields)
                Assert.True(modelled.Contains(FieldId.Create(entity, f)), $"{entity}.{f} not in model");
        }
    }
}
