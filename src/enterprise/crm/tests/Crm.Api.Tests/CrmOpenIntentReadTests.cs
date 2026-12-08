using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Crm.Api.Application.Querying;
using Crm.Api.Integration;
using Microsoft.Extensions.DependencyInjection;
using Temporalio.Exceptions;
using Temporalio.Testing;
using Xunit;

// Need a SQL Server database: set CRM_TEST_CONNECTION (see CustomerApiTests). Skipped otherwise.
// Runs the real activity inside a Temporal ActivityEnvironment against the real EF reader; customers are seeded via the API.
public class CrmOpenIntentReadTests(CrmFactory f) : IClassFixture<CrmFactory>
{
    private static readonly string TenantA = $"ta-{Guid.NewGuid():N}";
    private static readonly string TenantB = $"tb-{Guid.NewGuid():N}";

    private static void RequireDb() => Skip.If(CrmFactory.Connection is null, "CRM_TEST_CONNECTION not set");

    private async Task<int> Seed(string tenant, string name)
    {
        var r = await f.As(tenant, "seed", "crm-sales").PostAsJsonAsync("/api/v1/customers",
            new { kind = "Business", name, email = $"{Guid.NewGuid():N}@x.test", phone = "021 555 0100" });
        Assert.Equal(HttpStatusCode.Created, r.StatusCode);
        return (await r.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("id").GetInt32();
    }

    private async Task<OpenIntentFragmentResult> Run(string tenant, string intentJson)
    {
        using var scope = f.Services.CreateScope();
        var activities = new CrmOpenIntentActivities(scope.ServiceProvider.GetRequiredService<CrmIntentReader>());
        var intent = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(intentJson)!;
        var req = new OpenIntentFragmentRequest(1, tenant, null, "f1", intent);
        return await new ActivityEnvironment().RunAsync(() => activities.Read(req));
    }

    private async Task<IReadOnlyList<CustomerCandidate>> SearchCandidates(string tenant, string phrase)
    {
        using var scope = f.Services.CreateScope();
        var activities = new CrmOpenIntentActivities(scope.ServiceProvider.GetRequiredService<CrmIntentReader>());
        var request = new CustomerCandidateRequest(tenant, phrase);
        return await new ActivityEnvironment().RunAsync(() => activities.SearchCustomerCandidates(request));
    }

    private static List<JsonElement> Rows(OpenIntentFragmentResult r) =>
        ((IEnumerable<IReadOnlyDictionary<string, object?>>)r.Data["rows"]!)
        .Select(row => JsonSerializer.SerializeToElement(row)).ToList();

    [SkippableFact]
    public async Task Reads_only_the_requesting_tenants_rows()
    {
        RequireDb();
        var idA = await Seed(TenantA, "Alpha Ltd");
        await Seed(TenantB, "Bravo Ltd");

        var res = await Run(TenantA, """{"read":"Customer","select":["Id","Name","TenantId"]}""");
        var rows = Rows(res);
        Assert.NotEmpty(rows);
        Assert.All(rows, r => Assert.Equal(TenantA, r.GetProperty("TenantId").GetString()));
        Assert.Contains(rows, r => r.GetProperty("Id").GetInt32() == idA && r.GetProperty("Name").GetString() == "Alpha Ltd");
        Assert.DoesNotContain(rows, r => r.GetProperty("Name").GetString() == "Bravo Ltd");
        Assert.Equal(rows.Count, res.Data["count"]);
    }


    [SkippableFact]
    public async Task Customer_candidates_are_partial_matched_and_tenant_scoped()
    {
        RequireDb();
        var idA = await Seed(TenantA, "Acme Limited");
        var idA2 = await Seed(TenantA, "Acme Holdings");
        await Seed(TenantB, "Acme International");

        var candidates = await SearchCandidates(TenantA, "Acme");
        Assert.Contains(candidates, c => c.CustomerId == idA && c.Name == "Acme Limited");
        Assert.Contains(candidates, c => c.CustomerId == idA2 && c.Name == "Acme Holdings");
        Assert.DoesNotContain(candidates, c => c.Name == "Acme International");
    }

    [SkippableFact]
    public async Task Customer_candidate_search_returns_no_rows_for_an_unmatched_phrase()
    {
        RequireDb();
        await Seed(TenantA, "Known Customer");
        Assert.Empty(await SearchCandidates(TenantA, "No Such Customer"));
    }

    [SkippableFact]
    public async Task A_where_cannot_reach_another_tenants_row()
    {
        RequireDb();
        await Seed(TenantA, "Alpha Two");
        var idB = await Seed(TenantB, "Bravo Two");

        var res = await Run(TenantA, $$"""{"read":"Customer","select":["Id"],"where":{"Id":{{idB}}}}""");
        Assert.Empty(Rows(res));
    }

    [SkippableFact]
    public async Task A_smuggled_tenant_is_rejected_non_retryably()
    {
        RequireDb();
        var e = await Assert.ThrowsAsync<ApplicationFailureException>(() =>
            Run(TenantA, $$"""{"read":"Customer","select":["Id"],"tenantId":"{{TenantB}}"}"""));
        Assert.Equal("IntentRejected", e.ErrorType);
        Assert.True(e.NonRetryable);
        e = await Assert.ThrowsAsync<ApplicationFailureException>(() =>
            Run(TenantA, $$"""{"read":"Customer","select":["Id"],"where":{"TenantId":"{{TenantB}}"}}"""));
        Assert.Equal("IntentRejected", e.ErrorType);
    }

    [SkippableFact]
    public async Task Audit_columns_and_internal_entities_are_not_readable()
    {
        RequireDb();
        foreach (var intent in new[]
        {
            """{"read":"Customer","select":["CreatedBy"]}""",
            """{"read":"Quote","select":["SubmittedBy"]}""",
            """{"read":"OutboxMessage","select":["Id"]}""",
            """{"read":"Nope","select":["Id"]}""",
        })
        {
            var e = await Assert.ThrowsAsync<ApplicationFailureException>(() => Run(TenantA, intent));
            Assert.Equal("IntentRejected", e.ErrorType);
            Assert.True(e.NonRetryable);
        }
    }

    [SkippableFact]
    public async Task Missing_tenant_is_unauthorized_and_non_retryable()
    {
        RequireDb();
        var e = await Assert.ThrowsAsync<ApplicationFailureException>(() =>
            Run("", """{"read":"Customer","select":["Id"]}"""));
        Assert.Equal("Unauthorized", e.ErrorType);
        Assert.True(e.NonRetryable);
    }

    [SkippableFact]
    public async Task Rows_use_semantic_field_names_and_order_and_take_apply()
    {
        RequireDb();
        var t = $"to-{Guid.NewGuid():N}";
        await Seed(t, "A1"); await Seed(t, "B2"); await Seed(t, "C3");
        var res = await Run(t, """{"read":"Customer","select":["Name"],"orderBy":[{"field":"Name","direction":"desc"}],"take":2}""");
        var rows = Rows(res);
        Assert.Equal(["C3", "B2"], rows.Select(r => r.GetProperty("Name").GetString()).ToArray());
    }
}
