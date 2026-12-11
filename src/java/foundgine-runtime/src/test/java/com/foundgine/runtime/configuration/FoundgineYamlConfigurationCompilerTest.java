package com.foundgine.runtime.configuration;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import org.junit.jupiter.api.Test;

class FoundgineYamlConfigurationCompilerTest {
    @Test
    void acceptsEverySharedValidFixture() throws IOException {
        for (String fixture : List.of(
                "valid/customer-integration.yaml",
                "valid/db-entity.yaml",
                "valid/db-storage.yaml",
                "valid/api-entity.yaml",
                "valid/api-endpoints.yaml",
                "valid/services.yaml",
                "valid/versioned-customer.yaml")) {
            assertDoesNotThrow(() -> FoundgineYamlConfigurationCompiler.compile(read(fixture)), fixture);
        }
    }

    @Test
    void rejectsEverySharedInvalidFixture() throws IOException {
        for (String fixture : List.of(
                "invalid/conflicting-source.yaml",
                "invalid/duplicate-integration-id.yaml",
                "invalid/duplicate-version.yaml",
                "invalid/invalid-hook.yaml",
                "invalid/invalid-db-storage.yaml",
                "invalid/invalid-mapping.yaml",
                "invalid/kind-payload-mismatch.yaml",
                "invalid/missing-api-base-url-ref.yaml",
                "invalid/missing-authentication.yaml",
                "invalid/missing-service.yaml",
                "invalid/model-without-integration.yaml",
                "invalid/secret-inline.yaml",
                "invalid/unknown-db-storage-facet.yaml",
                "invalid/unknown-field.yaml",
                "invalid/unknown-model-ref.yaml",
                "invalid/unknown-operation-policy.yaml")) {
            assertThrows(FoundgineYamlConfigurationException.class,
                    () -> FoundgineYamlConfigurationCompiler.compile(read(fixture)), fixture);
        }
    }

    @Test
    void producesSharedCanonicalFingerprints() throws IOException {
        assertEquals("5d274e25c10cbdd2784cad3e1d56e632a17cc3a05cc6d72975d47919533e98bb", compile("valid/customer-integration.yaml").fingerprint());
        assertEquals("26b12165f80eaf6272b69be645accdbf76c630b5f276e8e0a40aec479353fc5a", compile("valid/db-entity.yaml").fingerprint());
        assertEquals("af4039c0c569417a405b9abda6b15e956ce36add3bfd00410a25a346d40a1952", compile("valid/db-storage.yaml").fingerprint());
        assertEquals("da6a37978810791ee70a693f90254d5f8230f83d974f16684adf475c7daaecb9", compile("valid/api-entity.yaml").fingerprint());
        assertEquals("8eed53033b90fdaac605a04f89a7d8d4593b36947e3375fe9afd468d6c140241", compile("valid/api-endpoints.yaml").fingerprint());
        assertEquals("4a9c273570a0825aec6e6686eb853fa02fcf34d09a20ec816b724333041e557c", compile("valid/services.yaml").fingerprint());
        assertEquals("66ac08d464016e0cfa41749654f205c9a88ff2d025b55af447cc8f805e08d4ff", compile("valid/versioned-customer.yaml").fingerprint());
    }

    @Test
    void federationCompilerResolvesDomainOwnershipIdentityAnchorsAndRelationships() throws IOException {
        var compilation = compile("valid/federation.yaml");
        var plan = FoundgineYamlFederationCompiler.compile(compilation);
        assertEquals(2, plan.domains().size());
        assertEquals(1, plan.identities().size());
        assertEquals(2, plan.identities().get(0).anchors().size());
        assertEquals("BillingAccount", plan.relationships().get(0).model());
        assertEquals("customer-health", plan.workflows().get(0).name());
        assertEquals(2, plan.workflows().get(0).outputFields().size());
        assertEquals(compilation.fingerprint(), plan.configurationFingerprint());
    }

    @Test
    void federationExecutionPlanReusesExistingIntegrationBindings() throws IOException {
        var compilation = compile("valid/federation.yaml");
        var plan = FoundgineYamlFederationCompiler.compileExecutionPlan(compilation, null);
        var finance = plan.domains().stream().filter(x -> x.id().equals("finance")).findFirst().orElseThrow();
        var billing = finance.models().get(0);
        assertEquals("BillingAccount", billing.name());
        assertEquals("db", billing.sourceKind());
        assertEquals(1, plan.integrations().databaseSources().stream().filter(x -> x.modelName().equals("BillingAccount")).count());
    }

    @Test
    void federationCompilerRejectsAnAnchorToAnUnownedModel() throws IOException {
        String yaml = read("valid/federation.yaml").replace("domain: finance, model: BillingAccount", "domain: crm, model: BillingAccount");
        var error = assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile(yaml));
        assertTrue(String.join(" ", error.errors()).contains("does not match declared model ownership"));
    }

    @Test
    void rejectsMultipleYamlDocuments() {
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile("schemaVersion: 1\n---\nschemaVersion: 1\n"));
    }

    @Test
    void rejectsDuplicateYamlMappingKeys() {
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile("schemaVersion: 1\nschemaVersion: 1\n"));
    }

    @Test
    void activationPlanRequiresExplicitVersionWhenLogicalModelHasMultipleVersions() throws IOException {
        var compilation = compile("valid/versioned-customer.yaml");
        var error = assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, null));
        assertTrue(String.join(" ", error.errors()).contains("select one explicitly"));
    }

    @Test
    void activationPlanSelectsTheRequestedSourceVersion() throws IOException {
        var compilation = compile("valid/versioned-customer.yaml");
        for (String version : List.of("v1", "v2", "v3")) {
            var plan = FoundgineYamlConfigurationCompiler.createActivationPlan(
                    compilation, java.util.Map.of("Customer", version));
            var customer = assertEqualsAndReturn(version, plan.models().get(0).version());
            if (version.equals("v3")) {
                assertNotNull(plan.models().get(0).database());
                assertNull(plan.models().get(0).api());
            } else {
                assertNotNull(plan.models().get(0).api());
                assertEquals(version.equals("v1") ? "crm-legacy" : "crm-next", plan.models().get(0).api().domainRef());
            }
        }
    }

    @Test
    void activationPlanCarriesHostOwnedRequirementsWithoutCredentials() throws IOException {
        var plan = FoundgineYamlConfigurationCompiler.createActivationPlan(
                compile("valid/customer-integration.yaml"), null);
        assertEquals("CustomerManagement", plan.domainName());
        assertEquals("customer-enrichment", plan.services().get(0).id());
        assertEquals("secrets/crm-oauth", plan.authentication().get(0).credentialRef());
        assertTrue(plan.endpoints().stream().anyMatch(x -> x.id().equals("get-customer")));
        assertEquals("enrichment-hook", plan.hooks().get(0).id());
        assertEquals("customer-enrichment", plan.hooks().get(0).serviceRef());
    }

    @Test
    void integrationCompilerProducesSelectedDatabaseAndHttpDescriptors() throws IOException {
        var compilation = compile("valid/customer-integration.yaml");
        var plan = FoundgineYamlIntegrationCompiler.compile(compilation, null);

        assertEquals("Order", plan.databaseSources().get(0).modelName());
        assertEquals("erp-postgres", plan.databaseSources().get(0).connectionRef());
        assertEquals("sales", plan.databaseSources().get(0).schema());
        assertEquals("orders", plan.databaseSources().get(0).table());
        assertEquals("customer_id", plan.databaseSources().get(0).propertyMappings().get("CustomerId"));

        var api = plan.apiDomains().get(0);
        assertEquals("crm", api.id());
        assertEquals("config:crm.base-url", api.baseUrlRef());
        assertEquals("crm-oauth", api.authenticationRef());
        assertTrue(api.endpoints().stream().anyMatch(x -> x.id().equals("get-customer") && x.method().equals("GET")));
        assertTrue(api.endpoints().stream().anyMatch(x -> x.id().equals("create-customer") && x.method().equals("POST")));
        assertTrue(plan.operations().stream().anyMatch(x -> x.modelName().equals("Customer")
                && x.id().equals("GetCustomer") && x.endpointRef().equals("get-customer")
                && x.requiredClaims().contains("customers.read")));
        assertTrue(plan.operations().stream().anyMatch(x -> x.modelName().equals("Customer")
                && x.id().equals("EnrichCustomer") && x.hookRefs().contains("enrichment-hook")));
        assertEquals(compilation.fingerprint(), plan.configurationFingerprint());
    }

    @Test
    void integrationCompilerRegistersProviderNeutralMetadataInTheExistingRegistry() throws IOException {
        var compilation = compile("valid/customer-integration.yaml");
        var registry = new MetadataRegistry();
        var metadata = FoundgineYamlIntegrationCompiler.registerMetadata(compilation, registry, null);

        assertSame(metadata, registry.getIntegrationMetadata("CustomerManagement", "v1"));
        assertEquals(compilation.fingerprint(), metadata.configurationFingerprint());
        assertEquals(1, metadata.databaseSources().size());
        assertEquals(1, metadata.apiSources().size());
        assertEquals(1, metadata.apiDomains().size());
        assertEquals(2, metadata.operations().size());
        assertEquals("customers.read", metadata.operations().stream().filter(x -> x.id().equals("GetCustomer"))
                .findFirst().orElseThrow().requiredClaims().get(0));
        assertThrows(IllegalStateException.class, () -> FoundgineYamlIntegrationCompiler.registerMetadata(compilation, registry, null));
    }

    @Test
    void integrationCompilerValidatesAndRegistersMappingsFailClosed() throws IOException {
        String yaml = read("valid/customer-integration.yaml").replace("extensions:\n",
                "mappings:\n  - id: customer-name\n    kind: property\n    source: crm.Customer.fullName\n    target: Customer.Name\n    required: true\n  - id: customer-response\n    kind: response\n    source: crm.Customer\n    target: Customer\n\nextensions:\n");
        var compilation = FoundgineYamlConfigurationCompiler.compile(yaml);
        var registry = new MetadataRegistry();
        var metadata = FoundgineYamlIntegrationCompiler.registerMetadata(compilation, registry, null);
        assertEquals(2, metadata.mappings().size());
        assertEquals("Customer.Name", metadata.mappings().stream().filter(x -> x.id().equals("customer-name"))
                .findFirst().orElseThrow().target());
        String duplicateTarget = yaml.replace("target: Customer\n", "target: Customer.Name\n");
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlIntegrationCompiler.compile(FoundgineYamlConfigurationCompiler.compile(duplicateTarget), null));
    }

    private static IFoundgineYamlTransformation lowerCase() {
        return (value, mappingId) -> value == null ? null : ((String) value).toLowerCase(java.util.Locale.ROOT);
    }

    @Test
    void mappingProjectorProjectsResponsesAndBuildsRequestsFailClosed() throws IOException {
        String yaml = read("valid/customer-integration.yaml")
                .replace("\nservices:\n", "\nservices:\n- id: lower-case\n  kind: transformation\n  contract: Text\n  contractVersion: v1\n")
                .replace("extensions:\n", "mappings:\n  - id: customer-name\n    kind: response\n    source: crm.Customer.fullName\n    target: Customer.Name\n    required: true\n  - id: customer-email\n    kind: response\n    source: crm.Customer.mail\n    target: Customer.Email\n    transformRef: lower-case\n  - id: customer-id-request\n    kind: request\n    source: Customer.Id\n    target: crm.customerId\n\nextensions:\n");
        var metadata = FoundgineYamlIntegrationCompiler.registerMetadata(
                FoundgineYamlConfigurationCompiler.compile(yaml), new MetadataRegistry(), null);
        var projector = new FoundgineYamlMappingProjector(metadata,
                id -> id.equals("lower-case") ? lowerCase() : null);
        Map<String, Object> row = new java.util.HashMap<>();
        row.put("Id", "3F2504E0-4F89-11D3-9A0C-0305E82C3301");
        row.put("fullName", "Ada Lovelace");
        row.put("mail", "ADA@EXAMPLE.COM");
        var projected = projector.projectResponse("Customer", "v1", row);
        assertEquals("Ada Lovelace", projected.get("Name"));
        assertEquals("ada@example.com", projected.get("Email"));
        assertEquals(java.util.UUID.fromString("3f2504e0-4f89-11d3-9a0c-0305e82c3301"), projected.get("Id"));

        Map<String, Object> missingName = new java.util.HashMap<>();
        missingName.put("Id", "3F2504E0-4F89-11D3-9A0C-0305E82C3301");
        missingName.put("mail", "x@example.com");
        assertThrows(FoundgineYamlConversionException.class, () -> projector.projectResponse("Customer", "v1", missingName));
        assertThrows(IllegalStateException.class, () -> new FoundgineYamlMappingProjector(metadata, id -> null));

        assertEquals("abc", projector.buildRequest(Map.of("Id", "abc")).get("customerId"));
    }

    @Test
    void integrationValidatorRejectsMismatchedAndNonJoinableRelationshipKeys() throws IOException {
        String yaml = read("valid/customer-integration.yaml");
        var metadata = FoundgineYamlIntegrationCompiler.registerMetadata(
                FoundgineYamlConfigurationCompiler.compile(yaml), new MetadataRegistry(), null);
        assertEquals("uuid", metadata.models().stream().filter(x -> x.name().equals("Order")).findFirst().orElseThrow()
                .properties().stream().filter(x -> x.name().equals("CustomerId")).findFirst().orElseThrow().type());

        String key = "  - name: CustomerId\n    type: uuid";
        assertTrue(yaml.contains(key));
        var mismatch = assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlIntegrationCompiler.registerMetadata(FoundgineYamlConfigurationCompiler.compile(
                        yaml.replace(key, "  - name: CustomerId\n    type: string")), new MetadataRegistry(), null));
        assertTrue(mismatch.errors().stream().anyMatch(x -> x.contains("incompatible key types")));

        var nonJoinable = assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlIntegrationCompiler.registerMetadata(FoundgineYamlConfigurationCompiler.compile(
                        yaml.replace(key, "  - name: CustomerId\n    type: decimal")), new MetadataRegistry(), null));
        assertTrue(nonJoinable.errors().stream().anyMatch(x -> x.contains("join keys must be")));
    }

    @Test
    void integrationCompilerHonorsExplicitEntityVersionSelection() throws IOException {
        var compilation = compile("valid/versioned-customer.yaml");
        var v1 = FoundgineYamlIntegrationCompiler.compile(compilation, Map.of("Customer", "v1"));
        assertEquals("crm-legacy", v1.apiDomains().get(0).id());
        assertTrue(v1.databaseSources().isEmpty());
        var v2 = FoundgineYamlIntegrationCompiler.compile(compilation, Map.of("Customer", "v2"));
        assertEquals("crm-next", v2.apiDomains().get(0).id());
        var v3 = FoundgineYamlIntegrationCompiler.compile(compilation, Map.of("Customer", "v3"));
        assertEquals("Customer", v3.databaseSources().get(0).modelName());
        assertTrue(v3.apiDomains().isEmpty());
    }

    private static String assertEqualsAndReturn(String expected, String actual) {
        assertEquals(expected, actual);
        return actual;
    }

    private static FoundgineYamlCompilation compile(String name) throws IOException {
        return FoundgineYamlConfigurationCompiler.compile(read(name));
    }

    @Test
    void splitFilesCompileToTheSameFingerprintAsOneFile() throws IOException {
        var split = FoundgineYamlConfigurationCompiler.compileResource(getClass(), "/split/customer-integration.yaml");
        assertEquals(compile("valid/customer-integration.yaml").fingerprint(), split.fingerprint());
    }

    @Test
    void includesFailClosedOnUnsafeMissingRepeatedOrMisplacedContent() {
        String head = "schemaVersion: 1\ndomain: {name: Demo, namespace: Example.Demo, version: v1}\n";
        for (String path : new String[] {"../x.yaml", "/x.yaml", "a/../x.yaml", "C:/x.yaml", "x.txt"})
            assertIncludeError(java.util.Map.of("root.yaml", head + "include: ['" + path + "']\n"), "Unsafe");
        assertIncludeError(java.util.Map.of("root.yaml", head + "include: [a.yaml]\n"), "not found");
        assertIncludeError(java.util.Map.of("root.yaml", head + "include: [a.yaml, a.yaml]\n",
                "a.yaml", "models: []\n"), "more than once");
        assertIncludeError(java.util.Map.of("root.yaml", head + "include: [a.yaml]\n",
                "a.yaml", "include: [root.yaml]\n"), "more than once");
        assertIncludeError(java.util.Map.of("root.yaml", head + "include: [a.yaml]\n",
                "a.yaml", "domain: {name: Other}\n"), "only allowed in the root file");
    }

    @Test
    void versionedRelationshipTargetsMustSatisfyTheJoinInEveryVersion() {
        String yaml = """
                schemaVersion: 1
                domain: { name: Demo, namespace: Example.Demo, version: v1 }
                models:
                  - name: Line
                    version: v1
                    properties: [{ name: Id, type: uuid }, { name: ProductId, type: uuid }]
                    semantic:
                      relationships: [{ name: product, target: Product, cardinality: one, sourceProperty: ProductId, targetProperty: Id }]
                  - name: Product
                    version: v1
                    properties: [{ name: Id, type: uuid }]
                  - name: Product
                    version: v2
                    properties: [{ name: Id, type: SECOND }]
                integrations:
                  - { id: line-v1-db, kind: db, model: Line@v1, db: { connectionRef: db, table: lines } }
                  - { id: product-v1-db, kind: db, model: Product@v1, db: { connectionRef: db, table: products } }
                  - { id: product-v2-db, kind: db, model: Product@v2, db: { connectionRef: db, table: products } }
                """;
        assertDoesNotThrow(() -> FoundgineYamlConfigurationCompiler.compile(yaml.replace("SECOND", "uuid")));
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile(yaml.replace("SECOND", "string")));
    }

    @Test
    void declaredAssetsMustSatisfyEveryConnectionReference() {
        String yaml = """
                schemaVersion: 1
                domain: { name: Demo, namespace: Example.Demo, version: v1 }
                assets: [{ id: main-db, kind: postgres, connectionStringRef: REF }]
                models:
                  - name: Customer
                    version: v1
                    properties: [{ name: Id, type: uuid }]
                integrations:
                  - { id: customer-v1-db, kind: db, model: Customer@v1, db: { connectionRef: TARGET, table: customers } }
                """;
        String valid = yaml.replace("REF", "secrets/main-db").replace("TARGET", "main-db");
        assertDoesNotThrow(() -> FoundgineYamlConfigurationCompiler.compile(valid));
        assertThrows(FoundgineYamlConfigurationException.class, () -> FoundgineYamlConfigurationCompiler.compile(
                yaml.replace("REF", "secrets/main-db").replace("TARGET", "man-db")));
        assertThrows(FoundgineYamlConfigurationException.class, () -> FoundgineYamlConfigurationCompiler.compile(
                yaml.replace("REF", "\"Host=db;Password=x\"").replace("TARGET", "main-db")));
    }

    private static void assertIncludeError(java.util.Map<String, String> files, String expected) {
        var error = assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile("root.yaml", files::get));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    @Test
    void canonicalFingerprintIgnoresYamlKeyOrderAndComments() {
        String first = "schemaVersion: 1\ndomain: {name: Demo, namespace: Example.Demo, version: v1}\nmodels:\n  - name: Customer\n    version: v1\n    properties: [{name: Id, type: uuid}]\nintegrations:\n  - {id: customer-v1-db, kind: db, model: Customer@v1, db: {connectionRef: customer-db, table: customer}}\n";
        String second = "# order and comments are not semantic\nintegrations:\n  - model: Customer@v1\n    db: {table: customer, connectionRef: customer-db}\n    kind: db\n    id: customer-v1-db\nmodels:\n  - properties: [{type: uuid, name: Id, nullable: false}]\n    contractVersion: v1\n    version: v1\n    name: Customer\ndomain: {version: v1, namespace: Example.Demo, name: Demo}\nschemaVersion: 1\n";
        assertEquals(
                FoundgineYamlConfigurationCompiler.compile(first).fingerprint(),
                FoundgineYamlConfigurationCompiler.compile(second).fingerprint());
    }


    @Test
    void integrationOnlyPropertiesDoNotBecomeSemanticFieldOverlays() {
        String yaml = """
                schemaVersion: 1
                domain: { name: IntegrationOnly, namespace: Example.IntegrationOnly, version: v1 }
                models:
                  - name: Customer
                    version: v1
                    properties:
                      - { name: Id, type: uuid, classification: identifier }
                      - { name: ExternalId, type: uuid, semantic: false }
                integrations:
                  - id: customer-v1-db
                    kind: db
                    model: Customer@v1
                    db: { connectionRef: customers, table: customers }
                """;
        var compilation = FoundgineYamlConfigurationCompiler.compile(yaml);
        var model = FoundgineYamlSemanticModelCompiler.compile(compilation, null);

        assertEquals("Id", model.entities().iterator().next().fields().iterator().next().name());
    }

    @Test
    void rejectsWeightedAliasesOutsideTheEvidenceRange() {
        String yaml = """
                schemaVersion: 1
                domain: { name: AliasWeights, namespace: Example.AliasWeights, version: v1 }
                models:
                  - name: Customer
                    version: v1
                    properties: [{ name: Id, type: uuid }]
                    semantic:
                      aliasWeights: { Client: 0 }
                integrations:
                  - id: customer-v1-db
                    kind: db
                    model: Customer@v1
                    db: { connectionRef: customers, table: customers }
                """;
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlConfigurationCompiler.compile(yaml));
    }

    @Test
    void semanticModelCompilerMaterializesTheSelectedYamlContract() throws IOException {
        var compilation = compile("valid/customer-integration.yaml");
        var model = FoundgineYamlSemanticModelCompiler.compile(compilation, null);
        assertTrue(model.isFrozen());
        assertEquals("v1", model.versionLabel().orElseThrow());
        assertEquals(2, model.entities().size());
        var customer = model.resolveEntity("Customer");
        assertTrue(customer.effectiveAliases().stream().anyMatch(a -> a.name().equals("Client")));
        assertTrue(customer.relationships().stream().anyMatch(r -> r.name().equals("Orders")
                && model.get(r.target()).name().equals("Order")));
        assertTrue(customer.fields().stream().filter(f -> f.name().equals("Email")).findFirst().orElseThrow().isNullable());
        assertEquals("personal", customer.fields().stream().filter(f -> f.name().equals("Email")).findFirst().orElseThrow().classification());
        var reclassified = FoundgineYamlConfigurationCompiler.compile(
                read("valid/customer-integration.yaml").replace("classification: personal", "classification: internal"));
        assertNotEquals(model.contractFingerprint(), FoundgineYamlSemanticModelCompiler.compile(reclassified, null).contractFingerprint());
    }

    @Test
    void semanticModelCompilerRequiresExplicitVersionForVersionedEntity() throws IOException {
        var compilation = compile("valid/versioned-customer.yaml");
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> FoundgineYamlSemanticModelCompiler.compile(compilation, null));
        var model = FoundgineYamlSemanticModelCompiler.compile(compilation, Map.of("Customer", "v2"));
        assertEquals("ExternalId", model.entities().iterator().next().fields().stream()
                .filter(f -> f.name().equals("ExternalId")).findFirst().orElseThrow().name());
    }

    @Test
    void semanticModelCompilerUsesExistingMetadataOverlayAndModelCatalog() throws IOException {
        var compilation = compile("valid/customer-integration.yaml");
        var registry = new MetadataRegistry();
        var overlay = FoundgineYamlSemanticModelCompiler.registerSemanticOverlay(compilation, registry, null);
        assertSame(overlay, registry.semanticOverlays().get(0));
        var discovered = com.foundgine.core.semantic.metadata.SemanticModelDiscovery.fromMetadata(registry).build();
        assertEquals(2, discovered.entities().size());
        assertEquals("personal", discovered.resolveEntity("Customer").fields().stream()
                .filter(f -> f.name().equals("Email")).findFirst().orElseThrow().classification());
        var catalog = FoundgineYamlSemanticModelCompiler.createModelCatalog(compilation, null);
        assertEquals("v1", catalog.defaultLabel());
        assertTrue(catalog.getDefault().model().isFrozen());
    }

    @Test
    void hostBindingsRequireExactHostOwnedServicesAuthenticationEndpointsAndHooks() throws IOException {
        var plan = FoundgineYamlConfigurationCompiler.createActivationPlan(compile("valid/customer-integration.yaml"), null);
        var resolutions = new java.util.concurrent.atomic.AtomicInteger();
        var host = new FoundgineYamlHostBindings()
                .registerService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v1", () -> { resolutions.incrementAndGet(); return new Object(); })
                .registerAuthentication("crm-oauth", "oauth2", "secrets/crm-oauth")
                .registerEndpoint("crm", "get-customer")
                .registerEndpoint("crm", "create-customer")
                .registerHook("enrichment-hook");
        assertDoesNotThrow(() -> host.validate(plan));
        assertEquals(0, resolutions.get());
        assertNotNull(host.resolveService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v1"));
        assertEquals(1, resolutions.get());
        assertThrows(FoundgineYamlConfigurationException.class,
                () -> new FoundgineYamlHostBindings().validate(plan));
        assertThrows(FoundgineYamlConfigurationException.class, () -> new FoundgineYamlHostBindings()
                .registerService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v2").validate(plan));
    }

    private static String read(String name) throws IOException {
        try (InputStream stream = FoundgineYamlConfigurationCompilerTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(stream, "Missing shared configuration fixture " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
