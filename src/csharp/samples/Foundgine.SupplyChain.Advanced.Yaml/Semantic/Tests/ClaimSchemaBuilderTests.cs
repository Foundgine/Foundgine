using Foundgine.Runtime.Authorization.Claims;
using Xunit;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantic.Tests;

public sealed class ClaimSchemaBuilderTests
{
    [Fact]
    public void Fluent_schema_builder_composes_reserved_keys_validators_and_expiry_bound_evidence()
    {
        var schema = new ClaimSchemaBuilder("TestVertical")
            .ReserveIdentity("tenant_id", "role")
            .MarkHostile("role")
            .Validate(new DelegateClaimValidator<int>("max_rows", value =>
                int.TryParse(value, out var parsed) && parsed is > 0 and <= 100
                    ? (true, null, parsed)
                    : (false, "Out of range.", 0)))
            .Validate(new DelegateClaimValidator<DateTimeOffset>("not_after", value =>
                DateTimeOffset.TryParse(value, out var parsed)
                    ? (true, null, parsed)
                    : (false, "Invalid timestamp.", default)))
            .Validate(new DelegateClaimValidator<string>("reason", value =>
                value.Length >= 3 ? (true, null, value) : (false, "Too short.", null)))
            .BindEvidenceToExpiry("not_after", TimeSpan.FromDays(1), ["reason"])
            .Build();

        Assert.True(schema.IsReserved("TENANT_ID"));
        Assert.True(schema.IsHostileReserved("ROLE"));
        Assert.Contains("reason", schema.EvidenceKeysBoundByExpiry);
        Assert.Equal(10, schema.GetValidator("max_rows")!.Validate("10").Value);
    }

    [Fact]
    public void Fluent_schema_builder_rejects_duplicate_validators_and_unbounded_evidence()
    {
        var builder = new ClaimSchemaBuilder("TestVertical")
            .Validate(new DelegateClaimValidator<string>("reason", value => (true, null, value)));

        Assert.Throws<InvalidOperationException>(() => builder.Validate(
            new DelegateClaimValidator<string>("reason", value => (true, null, value))));
        Assert.Throws<InvalidOperationException>(() => new ClaimSchemaBuilder("TestVertical")
            .BindEvidenceToExpiry("not_after", TimeSpan.FromDays(1), ["reason"])
            .Build());
    }
}
