using System;
using System.Collections.Generic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlAdapterContextTests
{
    private sealed class Credentials(string type = "oauth2") : IFoundgineYamlCredentialProvider
    {
        public FoundgineYamlResolvedCredential? Resolve(IntegrationAuthenticationMetadata authentication) =>
            authentication.Id == "crm-oauth" ? new FoundgineYamlResolvedCredential(type, "s3cret") : null;
    }

    private static IntegrationMetadata Integration() => new("Demo", "v1", "fp",
        [], [], [], []) { Authentication = [new IntegrationAuthenticationMetadata("crm-oauth", "oauth2", "secrets/crm-oauth")] };

    [Fact]
    public void PropagatesOnlyRequiredClaimsAndResolvesCredentialAtCallTime()
    {
        var context = FoundgineYamlAdapterContextFactory.Create(Integration(), "Customer", "crm-oauth",
            ["customers.read"], ["customers.read", "admin.all"], new Credentials());
        Assert.Equal("customers.read", Assert.Single(context.PropagatedClaims));
        Assert.Equal("s3cret", context.Credential!.Secret);
        Assert.DoesNotContain("s3cret", context.Credential.ToString(), StringComparison.Ordinal);
    }

    [Fact]
    public void FailsClosedForMissingClaimsUnknownAuthenticationUnresolvedOrWrongTypeCredentials()
    {
        var integration = Integration();
        var denied = Assert.Throws<UnauthorizedAccessException>(() => FoundgineYamlAdapterContextFactory.Create(
            integration, "Customer", "crm-oauth", ["customers.read"], ["orders.read"], new Credentials()));
        Assert.DoesNotContain("customers.read", denied.Message, StringComparison.Ordinal);
        Assert.Throws<InvalidOperationException>(() => FoundgineYamlAdapterContextFactory.Create(
            integration, "Customer", "missing", [], [], new Credentials()));
        Assert.Throws<InvalidOperationException>(() => FoundgineYamlAdapterContextFactory.Create(
            integration, "Customer", "crm-oauth", [], [], new Credentials("api-key")));
        Assert.Null(FoundgineYamlAdapterContextFactory.Create(integration, "Customer", null, [], [], new Credentials()).Credential);
    }
}
