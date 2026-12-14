using System.Net;
using System.Text.Json;
using {{Namespace}}.Api.Authorization;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Microsoft.AspNetCore.Mvc.Testing;
using Xunit;

namespace {{Namespace}}.Tests;

/// <summary>Yours to extend. `foundgine generate` writes this file once and never touches it again.</summary>
public sealed class ApiTests(WebApplicationFactory<Program> factory) : IClassFixture<WebApplicationFactory<Program>>
{
    [Fact]
    public async Task Health_responds()
    {
        var response = await factory.CreateClient().GetAsync("/health");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task Catalog_lists_the_models()
    {
        var response = await factory.CreateClient().GetAsync("/catalog");
        response.EnsureSuccessStatusCode();
        using var doc = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.True(doc.RootElement.GetProperty("entities").GetArrayLength() > 0);
    }

    [Fact]
    public void Placeholder_policy_denies_everything()
    {
        ISemanticAuthorizationPolicy policy = new DenyAllAuthorizationPolicy();
        var entity = EntityId.Create("Customer");
        Assert.False(policy.CanAccessEntity(entity));
        Assert.False(policy.CanWriteEntity(entity));
    }
}
