package com.foundgine.runtime.semantics;

import static org.junit.jupiter.api.Assertions.*;
import com.foundgine.core.semantic.SemanticModel;
import java.util.*;
import org.junit.jupiter.api.Test;

class FoundgineModelCatalogTest {
    @Test void labelDoesNotBecomeTheContractFingerprint() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        FoundgineModelCatalog catalog = new FoundgineModelCatalog(Map.of("v2", model), "v2");
        var registration = catalog.getDefault();
        assertEquals("v2", registration.model().versionLabel().orElseThrow());
        assertEquals("sha256:" + model.contractFingerprint(), registration.versions().semanticModelVersion());
        assertEquals(model.contractFingerprint(), registration.model().contractFingerprint());
    }

    @Test void multipleModelsRequireAnExplicitDefault() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new FoundgineModelCatalog(Map.of("v1", model, "v2", model), "v3"));
    }

    @Test void sameLabelCanRepresentChangedContentWithoutReusingIntegrityIdentity() {
        SemanticModel first = new SemanticModel(Map.of(), List.of());
        var customer = new com.foundgine.core.semantic.SemanticEntity(
                new com.foundgine.core.abstractions.EntityId(1),
                "Customer",
                new com.foundgine.core.semantic.SemanticFieldIdentity(
                        new com.foundgine.core.abstractions.FieldId(1), "id"),
                List.of(), List.of());
        SemanticModel changed = new SemanticModel(
                Map.of(new com.foundgine.core.abstractions.EntityId(1), customer), List.of());
        var firstRegistration = new FoundgineModelCatalog(Map.of("v2", first), "v2").get("v2");
        var changedRegistration = new FoundgineModelCatalog(Map.of("v2", changed), "v2").get("v2");
        assertEquals(firstRegistration.label(), changedRegistration.label());
        assertNotEquals(firstRegistration.versions().semanticModelVersion(),
                changedRegistration.versions().semanticModelVersion());
    }

    @Test void labelsAreCaseInsensitiveAndDuplicateLabelsAreRejected() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        Map<String, SemanticModel> duplicate = new LinkedHashMap<>();
        duplicate.put("v1", model);
        duplicate.put("V1", model);
        assertThrows(IllegalArgumentException.class, () -> new FoundgineModelCatalog(duplicate, "v1"));
    }

    @Test void unknownLabelsFailClosed() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var catalog = new FoundgineModelCatalog(Map.of("v1", model), "v1");
        assertThrows(NoSuchElementException.class, () -> catalog.get("v9"));
    }
    @Test void labelsAreBoundedAndRejectControlCharacters() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        String tooLong = "x".repeat(129);
        assertThrows(IllegalArgumentException.class,
                () -> new FoundgineModelCatalog(Map.of(tooLong, model), tooLong));
        assertThrows(IllegalArgumentException.class,
                () -> new FoundgineModelCatalog(Map.of("v\n1", model), "v\n1"));
    }

    @Test void labelsOutsideTheAsciiRuleAreRejectedEverywhere() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new FoundgineModelCatalog(Map.of("v 1", model), "v 1"));
        assertThrows(IllegalArgumentException.class,
                () -> new FoundgineModelCatalog(Map.of("v1", model), "v\u00e91"));
        var catalog = new FoundgineModelCatalog(Map.of("v1", model), "v1");
        assertThrows(IllegalArgumentException.class, () -> catalog.get("v/1"));
        assertEquals("v1", catalog.get(" v1 ").label());
    }

    @Test void versionedRuntimeCatalogRejectsUnknownLabelsBeforeCreatingAnEngine() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var models = new FoundgineModelCatalog(Map.of("v1", model, "v2", model), "v2");
        var runtimes = new FoundgineVersionedRuntimeCatalog(models, registration -> {
            throw new IllegalStateException("Factory must not run for an unknown label.");
        });
        assertThrows(NoSuchElementException.class, () -> runtimes.get("v9"));
    }

    @Test void runtimeCatalogStopsNewResolutionsDuringAndAfterRetirement() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var models = new FoundgineModelCatalog(Map.of("v1", model, "v2", model), "v2");
        var runtimes = new FoundgineVersionedRuntimeCatalog(models, registration -> {
            throw new IllegalStateException("Factory must not run for a retiring release.");
        });

        assertEquals(FoundgineModelLifecycleState.ACTIVE, runtimes.getLifecycleState("v1"));
        runtimes.beginRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRING, runtimes.getLifecycleState("v1"));
        assertThrows(IllegalStateException.class, () -> runtimes.get("v1"));

        runtimes.completeRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRED, runtimes.getLifecycleState("v1"));
        assertThrows(IllegalStateException.class, () -> runtimes.get("v1"));
        assertThrows(IllegalStateException.class, () -> runtimes.beginRetirement("v1"));
        assertEquals(FoundgineModelLifecycleState.ACTIVE, runtimes.getLifecycleState("v2"));
    }

    @Test void runtimeCatalogWaitsForExecutionLeasesBeforeCompletion() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var runtimes = new FoundgineVersionedRuntimeCatalog(
                new FoundgineModelCatalog(Map.of("v1", model), "v1"),
                registration -> (com.foundgine.runtime.IFoundgine) java.lang.reflect.Proxy.newProxyInstance(
                        com.foundgine.runtime.IFoundgine.class.getClassLoader(),
                        new Class<?>[] { com.foundgine.runtime.IFoundgine.class },
                        (proxy, method, args) -> { throw new UnsupportedOperationException("Lifecycle-only test proxy"); }));

        try (var lease = runtimes.acquire("v1")) {
            assertEquals(1, runtimes.getInFlightCount("v1"));
            runtimes.beginRetirement("v1");
            assertThrows(IllegalStateException.class, () -> runtimes.acquire("v1"));
            assertThrows(IllegalStateException.class, () -> runtimes.completeRetirement("v1"));
            assertEquals(FoundgineModelLifecycleState.RETIRING, runtimes.getLifecycleState("v1"));
        }
        assertEquals(0, runtimes.getInFlightCount("v1"));
        runtimes.completeRetirement("v1");
        assertEquals(FoundgineModelLifecycleState.RETIRED, runtimes.getLifecycleState("v1"));
    }

    @Test void runtimeCatalogClosesVersionOwnedEngineAfterDrain() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var closeCount = new java.util.concurrent.atomic.AtomicInteger();
        var runtimes = new FoundgineVersionedRuntimeCatalog(
                new FoundgineModelCatalog(Map.of("v1", model), "v1"),
                registration -> (com.foundgine.runtime.IFoundgine) java.lang.reflect.Proxy.newProxyInstance(
                        com.foundgine.runtime.IFoundgine.class.getClassLoader(),
                        new Class<?>[] { com.foundgine.runtime.IFoundgine.class, AutoCloseable.class },
                        (proxy, method, args) -> {
                            if (method.getName().equals("close")) { closeCount.incrementAndGet(); return null; }
                            throw new UnsupportedOperationException("Lifecycle-only test proxy");
                        }));
        try (var lease = runtimes.acquire("v1")) { }
        runtimes.beginRetirement("v1");
        runtimes.completeRetirement("v1");
        assertEquals(1, closeCount.get());
        assertEquals(FoundgineModelLifecycleState.RETIRED, runtimes.getLifecycleState("v1"));
    }

    @Test void runtimeCatalogRequiresRetirementBeforeCompletion() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var runtimes = new FoundgineVersionedRuntimeCatalog(
                new FoundgineModelCatalog(Map.of("v1", model), "v1"),
                registration -> { throw new IllegalStateException(); });
        assertThrows(IllegalStateException.class, () -> runtimes.completeRetirement("v1"));
        assertEquals(FoundgineModelLifecycleState.ACTIVE, runtimes.getLifecycleState("v1"));
    }


    @Test void versionRegistrationsKeepAuthorizationPoliciesIsolated() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var v1Policy = new TestAuthorizationPolicy(true);
        var v2Policy = new TestAuthorizationPolicy(false);
        var catalog = new FoundgineModelCatalog(
                Map.of("v1", model, "v2", model), "v2",
                Map.of("v1", v1Policy, "v2", v2Policy));
        assertSame(v1Policy, catalog.get("v1").authorizationPolicy());
        assertSame(v2Policy, catalog.get("v2").authorizationPolicy());
        assertNotSame(catalog.get("v1").authorizationPolicy(), catalog.get("v2").authorizationPolicy());
    }

    @Test void versionPolicyCannotBeAttachedToAnUnknownModel() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> new FoundgineModelCatalog(
                Map.of("v1", model), "v1", Map.of("v9", new TestAuthorizationPolicy(true))));
    }

    @Test void mutationSchemaAndProviderAreBoundToTheirModelRegistration() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        var schemaV1 = new TestMutationSchema();
        var schemaV2 = new TestMutationSchema();
        var providerV1 = new TestMutationProvider();
        var providerV2 = new TestMutationProvider();
        var catalog = new FoundgineModelCatalog(
                Map.of("v1", model, "v2", model), "v2",
                Map.of("v1", new TestAuthorizationPolicy(true), "v2", new TestAuthorizationPolicy(false)),
                Map.of("v1", new FoundgineMutationConfiguration(schemaV1, providerV1),
                        "v2", new FoundgineMutationConfiguration(schemaV2, providerV2)));

        assertSame(schemaV1, catalog.get("v1").mutationSchema());
        assertSame(providerV1, catalog.get("v1").mutationProvider());
        assertSame(schemaV2, catalog.get("v2").mutationSchema());
        assertSame(providerV2, catalog.get("v2").mutationProvider());
        assertNotSame(catalog.get("v1").mutationProvider(), catalog.get("v2").mutationProvider());
    }

    @Test void mutationConfigurationCannotBeAttachedToAnUnknownModel() {
        SemanticModel model = new SemanticModel(Map.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> new FoundgineModelCatalog(
                Map.of("v1", model), "v1", Map.of(),
                Map.of("v9", new FoundgineMutationConfiguration(new TestMutationSchema(), new TestMutationProvider()))));
    }

    private static final class TestMutationSchema implements com.foundgine.core.abstractions.MutationSchema {
        @Override public com.foundgine.core.abstractions.MutationEntitySchema getEntity(
                com.foundgine.core.abstractions.EntityId id) { throw new UnsupportedOperationException(); }
        @Override public com.foundgine.core.abstractions.MutationRelationshipSchema getRelationship(
                com.foundgine.core.abstractions.RelationshipId id) { throw new UnsupportedOperationException(); }
    }

    private static final class TestMutationProvider implements com.foundgine.core.execution.mutation.IMutationBatchExecutionProvider {
        @Override public com.foundgine.core.execution.mutation.MutationBatchResult executeBatch(
                com.foundgine.core.execution.mutation.ExecutionMutationIR ir,
                com.foundgine.core.execution.ExecutionContext context) { throw new UnsupportedOperationException(); }
    }

    private record TestAuthorizationPolicy(boolean allowed)
            implements com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy {
        @Override public boolean canAccessEntity(com.foundgine.core.abstractions.EntityId id) { return allowed; }
        @Override public boolean canAccessField(com.foundgine.core.abstractions.EntityId id,
                com.foundgine.core.abstractions.FieldId field) { return allowed; }
        @Override public boolean canAccessRelationship(com.foundgine.core.abstractions.EntityId id,
                com.foundgine.core.abstractions.RelationshipId relationship) { return allowed; }
    }

}
