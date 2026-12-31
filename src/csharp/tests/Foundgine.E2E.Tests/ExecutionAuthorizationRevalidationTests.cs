using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Xunit;
using Foundgine.Runtime.Authorization;

namespace Foundgine.E2E.Tests;

public sealed class ExecutionAuthorizationRevalidationTests
{
    [Fact]
    public async Task Current_authority_version_mismatch_fails_closed()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id")
                .Field(new Foundgine.Core.Abstractions.FieldId(1), "Id", typeof(long)))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(
            contract.ContractFingerprint,
            "auth-v1",
            AuthorizationVersion: 7,
            AuthorizationAuthorityFingerprint: "authority-v7");

        var validator = new SemanticExecutionAuthorizationRevalidator();

        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await validator.ValidateAsync(
                contract,
                evidence,
                new ExecutionAuthorizationAuthorityState(8, "authority-v8")));
    }

    [Fact]
    public async Task Versioned_evidence_without_current_authority_fails_closed()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id"))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(
            contract.ContractFingerprint, "auth-v1", AuthorizationVersion: 7,
            AuthorizationAuthorityFingerprint: "authority-v7");

        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await new SemanticExecutionAuthorizationRevalidator().ValidateAsync(
                contract, evidence, currentAuthority: null));
    }

    [Fact]
    public async Task Revoked_current_authority_fails_closed()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id")
                .Field(new Foundgine.Core.Abstractions.FieldId(1), "Id", typeof(long)))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(
            contract.ContractFingerprint,
            "auth-v1",
            AuthorizationVersion: 7,
            AuthorizationAuthorityFingerprint: "authority-v7");

        var validator = new SemanticExecutionAuthorizationRevalidator();

        await Assert.ThrowsAsync<UnauthorizedAccessException>(async () =>
            await validator.ValidateAsync(
                contract,
                evidence,
                new ExecutionAuthorizationAuthorityState(7, "authority-v7", Allowed: false)));
    }

    [Fact]
    public async Task Current_authority_fingerprint_mismatch_fails_closed()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id"))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(
            contract.ContractFingerprint, "auth-v7", AuthorizationVersion: 7,
            AuthorizationAuthorityFingerprint: "authority-v7");

        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await new SemanticExecutionAuthorizationRevalidator().ValidateAsync(
                contract, evidence,
                new ExecutionAuthorizationAuthorityState(7, "different-authority", Allowed: true)));
    }

    [Fact]
    public async Task Current_authority_without_fingerprint_fails_closed()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id"))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(
            contract.ContractFingerprint, "auth-v7", AuthorizationVersion: 7,
            AuthorizationAuthorityFingerprint: "authority-v7");

        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await new SemanticExecutionAuthorizationRevalidator().ValidateAsync(
                contract, evidence,
                new ExecutionAuthorizationAuthorityState(7, " ", Allowed: true)));
    }

    [Fact]
    public async Task Current_authority_cannot_validate_unversioned_evidence()
    {
        var model = new SemanticModelBuilder()
            .Entity(new Foundgine.Core.Abstractions.EntityId(1), "Customer", entity => entity
                .Identity(new Foundgine.Core.Abstractions.FieldId(1), "Id"))
            .Build();
        var contract = model.Freeze().CreateSnapshot();
        var evidence = new SemanticAuthorizationEvidence(contract.ContractFingerprint, "auth-v1");

        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await new SemanticExecutionAuthorizationRevalidator().ValidateAsync(
                contract, evidence,
                new ExecutionAuthorizationAuthorityState(1, "authority-v1", Allowed: true)));
    }

}
