using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Core.Semantic.Tests;

public sealed class FoundgineModelCatalogTests
{
    [Fact]
    public void Label_is_independent_from_the_content_fingerprint()
    {
        var model = new SemanticModelBuilder().Build();
        var catalog = new FoundgineModelCatalog([("v2", model)], "v2");
        var registration = catalog.GetDefault();

        Assert.Equal("v2", registration.Model.VersionLabel);
        Assert.Equal(model.ContractFingerprint, registration.Model.ContractFingerprint);
        Assert.Equal($"sha256:{model.ContractFingerprint}", registration.Versions.SemanticModelVersion);
    }

    [Fact]
    public void Same_label_can_represent_changed_content_without_reusing_integrity_identity()
    {
        var first = new SemanticModelBuilder().Build();
        var changed = new SemanticModelBuilder()
            .Entity(EntityId.Create("Customer"), "Customer", e => e
                .Identity(FieldId.Create("Customer", "Id"), "Id")
                .Field(FieldId.Create("Customer", "Name"), "Name", typeof(string)))
            .Build();

        var firstRegistration = new FoundgineModelCatalog([("v2", first)], "v2").Get("v2");
        var changedRegistration = new FoundgineModelCatalog([("v2", changed)], "v2").Get("v2");

        Assert.Equal(firstRegistration.Label, changedRegistration.Label);
        Assert.NotEqual(firstRegistration.Versions.SemanticModelVersion,
            changedRegistration.Versions.SemanticModelVersion);
    }

    [Fact]
    public void Multiple_models_require_a_registered_explicit_default()
    {
        var model = new SemanticModelBuilder().Build();
        Assert.Throws<InvalidOperationException>(() =>
            new FoundgineModelCatalog([("v1", model), ("v2", model)], "v3"));
    }

    [Fact]
    public void Labels_are_case_insensitive_and_unknown_versions_fail_closed()
    {
        var model = new SemanticModelBuilder().Build();
        Assert.Throws<InvalidOperationException>(() =>
            new FoundgineModelCatalog([("v1", model), ("V1", model)], "v1"));

        var catalog = new FoundgineModelCatalog([("v1", model)], "v1");
        Assert.Throws<KeyNotFoundException>(() => catalog.Get("v9"));
    }
    [Fact]
    public void Labels_are_bounded_and_reject_control_characters()
    {
        var model = new SemanticModelBuilder().Build();
        Assert.Throws<ArgumentException>(() => new FoundgineModelCatalog([("x".PadRight(129, 'x'), model)], "x".PadRight(129, 'x')));
        Assert.Throws<ArgumentException>(() => new FoundgineModelCatalog([("v\n1", model)], "v\n1"));
    }

    [Fact]
    public void Versioned_runtime_catalog_rejects_unknown_labels_before_creating_an_engine()
    {
        var model = new SemanticModelBuilder().Build();
        var models = new FoundgineModelCatalog([("v1", model), ("v2", model)], "v2");
        var runtimes = new FoundgineVersionedRuntimeCatalog(models, _ =>
            throw new InvalidOperationException("Factory must not run for an unknown label."));

        Assert.Throws<KeyNotFoundException>(() => runtimes.Get("v9"));
    }

    [Fact]
    public void Runtime_catalog_stops_new_resolutions_during_retirement_and_after_retirement()
    {
        var model = new SemanticModelBuilder().Build();
        var models = new FoundgineModelCatalog([("v1", model), ("v2", model)], "v2");
        var runtimes = new FoundgineVersionedRuntimeCatalog(models, _ =>
            throw new InvalidOperationException("Factory must not run for a retiring release."));

        Assert.Equal(FoundgineModelLifecycleState.Active, runtimes.GetLifecycleState("v1"));
        runtimes.BeginRetirement("v1");
        Assert.Equal(FoundgineModelLifecycleState.Retiring, runtimes.GetLifecycleState("v1"));
        Assert.Throws<InvalidOperationException>(() => runtimes.Get("v1"));

        runtimes.CompleteRetirement("v1");
        Assert.Equal(FoundgineModelLifecycleState.Retired, runtimes.GetLifecycleState("v1"));
        Assert.Throws<InvalidOperationException>(() => runtimes.Get("v1"));
        Assert.Throws<InvalidOperationException>(() => runtimes.BeginRetirement("v1"));
        Assert.Equal(FoundgineModelLifecycleState.Active, runtimes.GetLifecycleState("v2"));
    }

    [Fact]
    public void Runtime_catalog_waits_for_execution_leases_before_completion()
    {
        var model = new SemanticModelBuilder().Build();
        var runtimes = new FoundgineVersionedRuntimeCatalog(
            new FoundgineModelCatalog([("v1", model)], "v1"),
            _ => System.Reflection.DispatchProxy.Create<Foundgine.Runtime.IFoundgine, NullFoundgineProxy>());

        using var lease = runtimes.Acquire("v1");
        Assert.Equal(1, runtimes.GetInFlightCount("v1"));
        runtimes.BeginRetirement("v1");
        Assert.Throws<InvalidOperationException>(() => runtimes.Acquire("v1"));
        Assert.Throws<InvalidOperationException>(() => runtimes.CompleteRetirement("v1"));
        Assert.Equal(FoundgineModelLifecycleState.Retiring, runtimes.GetLifecycleState("v1"));
        lease.Dispose();
        Assert.Equal(0, runtimes.GetInFlightCount("v1"));
        runtimes.CompleteRetirement("v1");
        Assert.Equal(FoundgineModelLifecycleState.Retired, runtimes.GetLifecycleState("v1"));
    }

    public class NullFoundgineProxy : System.Reflection.DispatchProxy, IDisposable
    {
        public static int DisposeCount;
        public void Dispose() => Interlocked.Increment(ref DisposeCount);
        protected override object? Invoke(System.Reflection.MethodInfo? targetMethod, object?[]? args)
            => throw new NotSupportedException("The test proxy is only used as a lifecycle lease token.");
    }

    [Fact]
    public void Runtime_catalog_disposes_version_owned_engine_after_drain()
    {
        NullFoundgineProxy.DisposeCount = 0;
        var model = new SemanticModelBuilder().Build();
        var runtimes = new FoundgineVersionedRuntimeCatalog(
            new FoundgineModelCatalog([("v1", model)], "v1"),
            _ => System.Reflection.DispatchProxy.Create<Foundgine.Runtime.IFoundgine, NullFoundgineProxy>());
        using (runtimes.Acquire("v1")) { }
        runtimes.BeginRetirement("v1");
        runtimes.CompleteRetirement("v1");
        Assert.Equal(1, NullFoundgineProxy.DisposeCount);
    }

    [Fact]
    public void Runtime_catalog_requires_retirement_before_completion()
    {
        var model = new SemanticModelBuilder().Build();
        var runtimes = new FoundgineVersionedRuntimeCatalog(
            new FoundgineModelCatalog([("v1", model)], "v1"),
            _ => throw new InvalidOperationException());

        Assert.Throws<InvalidOperationException>(() => runtimes.CompleteRetirement("v1"));
        Assert.Equal(FoundgineModelLifecycleState.Active, runtimes.GetLifecycleState("v1"));
    }


    [Fact]
    public void Version_registration_keeps_authorization_policies_isolated()
    {
        var model = new SemanticModelBuilder().Build();
        var v1Policy = new TestAuthorizationPolicy(true);
        var v2Policy = new TestAuthorizationPolicy(false);
        var catalog = new FoundgineModelCatalog(
            [("v1", model), ("v2", model)], "v2",
            new Dictionary<string, ISemanticAuthorizationPolicy>
            {
                ["v1"] = v1Policy,
                ["v2"] = v2Policy
            });

        Assert.Same(v1Policy, catalog.Get("v1").AuthorizationPolicy);
        Assert.Same(v2Policy, catalog.Get("v2").AuthorizationPolicy);
        Assert.NotSame(catalog.Get("v1").AuthorizationPolicy, catalog.Get("v2").AuthorizationPolicy);
    }

    [Fact]
    public void Version_policy_cannot_be_attached_to_an_unknown_model()
    {
        var model = new SemanticModelBuilder().Build();
        Assert.Throws<InvalidOperationException>(() => new FoundgineModelCatalog(
            [("v1", model)], "v1",
            new Dictionary<string, ISemanticAuthorizationPolicy>
            {
                ["v9"] = new TestAuthorizationPolicy(true)
            }));
    }

    [Fact]
    public void Mutation_schema_and_provider_are_bound_to_their_model_registration()
    {
        var model = new SemanticModelBuilder().Build();
        var schemaV1 = new TestMutationSchema();
        var schemaV2 = new TestMutationSchema();
        var providerV1 = new TestMutationProvider();
        var providerV2 = new TestMutationProvider();
        var catalog = new FoundgineModelCatalog(
            [("v1", model), ("v2", model)], "v2",
            new Dictionary<string, ISemanticAuthorizationPolicy>
            {
                ["v1"] = new TestAuthorizationPolicy(true),
                ["v2"] = new TestAuthorizationPolicy(false)
            },
            new Dictionary<string, (IMutationSchema Schema, IMutationBatchExecutionProvider Provider)>
            {
                ["v1"] = (schemaV1, providerV1),
                ["v2"] = (schemaV2, providerV2)
            });

        Assert.Same(schemaV1, catalog.Get("v1").MutationSchema);
        Assert.Same(providerV1, catalog.Get("v1").MutationProvider);
        Assert.Same(schemaV2, catalog.Get("v2").MutationSchema);
        Assert.Same(providerV2, catalog.Get("v2").MutationProvider);
        Assert.NotSame(catalog.Get("v1").MutationProvider, catalog.Get("v2").MutationProvider);
    }

    [Fact]
    public void Mutation_configuration_cannot_be_attached_to_an_unknown_model()
    {
        var model = new SemanticModelBuilder().Build();
        Assert.Throws<InvalidOperationException>(() => new FoundgineModelCatalog(
            [("v1", model)], "v1", null,
            new Dictionary<string, (IMutationSchema Schema, IMutationBatchExecutionProvider Provider)>
            {
                ["v9"] = (new TestMutationSchema(), new TestMutationProvider())
            }));
    }

    private sealed class TestMutationSchema : IMutationSchema
    {
        public MutationEntitySchema GetEntity(EntityId entityId) => throw new NotSupportedException();
        public MutationRelationshipSchema GetRelationship(RelationshipId relationshipId) => throw new NotSupportedException();
    }

    private sealed class TestMutationProvider : IMutationBatchExecutionProvider
    {
        public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, Foundgine.Core.Execution.ExecutionContext context)
            => throw new NotSupportedException();
    }

    private sealed class TestAuthorizationPolicy(bool allowed) : ISemanticAuthorizationPolicy
    {
        public bool CanAccessEntity(EntityId entityId) => allowed;
        public bool CanAccessField(EntityId entityId, FieldId fieldId) => allowed;
        public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) => allowed;
    }

}
