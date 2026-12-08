package com.foundgine.providers.aot.generator;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.nio.file.*;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

class FoundgineAotProcessorParityTest {
    private static final String CLAIM_FORMAT_MODEL = """
            package fixture;
            import com.foundgine.core.semantic.configuration.*;
            import com.foundgine.runtime.authorization.FoundgineAuthorization;
            public final class LotAuthorizationModel extends FoundgineModel {
                static final int MIN = 1;
                static final int MAX = 10;
                static String claim() { return "scope"; }
                static String claimName() { return "evidence"; }
                static String pattern() { return "^R-\\\\d+$"; }
                public void configure(FoundgineModelRegistrar model) {
                    FoundgineAuthorization.authorization(model, Actor.class).claim(Actor::tenant, "tenant")
                        %s
                        .role("manager").read(Lot.class).update(Lot.class)
                        .capability(Lot.class, "Lot.Audit", c -> c%s);
                }
                public static final class Actor { public int tenant() { return 0; } }
                public static final class Lot { public int id() { return 0; } public int warehouseId() { return 0; } }
            }
            """;


    private static Compiled compileFormats(String narrowing, String evidence) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Path root = Files.createTempDirectory("foundgine-claim-format-test");
        Path source = root.resolve("LotAuthorizationModel.java");
        Files.writeString(source, CLAIM_FORMAT_MODEL.formatted(narrowing, evidence));
        Path generated = Files.createDirectories(root.resolve("generated"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        String cp = System.getProperty("java.class.path");
        var diagnostics = new java.io.StringWriter();
        int result = compiler.run(null, null, new java.io.PrintStream(new java.io.OutputStream() {
            @Override public void write(int b) { diagnostics.write(b); }
        }), "-cp", cp, "-processorpath", cp, "-processor", FoundgineAotProcessor.class.getName(),
                "-s", generated.toString(), "-d", classes.toString(), source.toString());
        return new Compiled(result, classes, generated, diagnostics.toString());
    }

    @Test
    void claim_formats_and_scopes_reach_the_generated_authorization_model() throws Exception {
        var compiled = compileFormats(
                ".claimScope(Lot.class, \"warehouse\", Lot::warehouseId, 3).readOnlyWhen(\"scope\", \"read-only\")",
                ".requiresEvidenceFormat(\"audit_ref\", \"^R-\\\\d+$\", 3, 12).requiresEvidenceFormat(\"note\", null, 8, 240).requiresEvidenceFormat(\"ticket\", \"^T-\\\\d+$\")");
        assertEquals(0, compiled.result(), compiled.diagnostics());
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] {compiled.classes().toUri().toURL()}, getClass().getClassLoader())) {
            var generated = loader.loadClass("fixture.GeneratedLotAuthorizationDeclaration");
            var declaration = (com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr)
                    generated.getMethod("createDeclaration").invoke(null);
            assertTrue(declaration.validate().isEmpty(), declaration.validate().toString());
            var evidence = declaration.roles().get(0).grants().get(0).capabilityConditions().get(0).evidence();
            assertEquals(3, evidence.size());
            var audit = evidence.stream().filter(e -> e.claimName().equals("audit_ref")).findFirst().orElseThrow();
            assertEquals("^R-\\d+$", audit.pattern());
            assertEquals(3, audit.minLength());
            assertEquals(12, audit.maxLength());
            var note = evidence.stream().filter(e -> e.claimName().equals("note")).findFirst().orElseThrow();
            assertNull(note.pattern());
            assertEquals(8, note.minLength());
            var lot = loader.loadClass("fixture.LotAuthorizationModel$Lot");
            var model = (com.foundgine.runtime.authorization.FoundgineAuthorizationModel) generated
                    .getMethod("createAuthorizationModel", java.util.Map.class).invoke(null, java.util.Map.of("Lot", lot));
            assertTrue(model.validateClaim("audit_ref", "R-123").valid());
            assertFalse(model.validateClaim("audit_ref", "X-123").valid());
            assertFalse(model.validateClaim("audit_ref", "R-1234567890123").valid());
            assertTrue(model.validateClaim("warehouse", "1,2,3").valid());
            assertFalse(model.validateClaim("warehouse", "1,2,3,4").valid());
            assertFalse(model.validateClaim("warehouse", "abc").valid());
            assertEquals(java.util.List.of("warehouse"), model.scopeClaims());
            assertEquals(java.util.List.of("scope"), model.readOnlyClaims());
            assertEquals(java.util.List.of("audit_ref", "note", "ticket"), model.evidenceClaims());
        }
    }

    @Test
    void unsupported_claim_format_forms_fail_instead_of_being_dropped() throws Exception {
        for (String evidence : new String[] {
                ".requiresEvidenceFormat(claimName(), null)",
                ".requiresEvidenceFormat(\"a\", pattern())",
                ".requiresEvidenceFormat(\"a\", null, MIN, 10)",
                ".requiresEvidenceFormat(\"a\", null, 5, 2)",
                ".requiresEvidenceFormat(\"a\", \"(\")" }) {
            var compiled = compileFormats("", evidence);
            assertNotEquals(0, compiled.result(), "must not compile silently: " + evidence);
        }
        for (String narrowing : new String[] {
                ".claimScope(Lot.class, claim(), Lot::id)",
                ".claimScope(Lot.class, \"w\", x -> x.id())",
                ".claimScope(Lot.class, \"w\", Lot::id, MAX)",
                ".readOnlyWhen(claim(), \"read-only\")" }) {
            var compiled = compileFormats(narrowing, "");
            assertNotEquals(0, compiled.result(), "must not compile silently: " + narrowing);
        }
    }

    @Test
    void generatesDeterministicMetadataWithoutReflection() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK compiler is required for AOT generator tests");

        Path root = Files.createTempDirectory("foundgine-aot-test");
        Path source = root.resolve("Fixture.java");
        Files.writeString(
                source,
                """
                package fixture;
                import com.foundgine.providers.aot.*;
                @FoundgineEntity(name="Customer")
                @FoundgineOrmEntity
                @FoundgineAlias(value="Client", weight=95)
                public class Fixture {
                    @FoundgineField(id=11, isPrimaryKey=true)
                    int id;
                    @FoundgineSemanticDimension("tenant")
                    String tenantId;
                    String name;
                    public int getId() { return id; }
                    public void setId(int id) { this.id = id; }
                    public String getName() { return name; }
                    public void setName(String name) { this.name = name; }
                    @FoundgineRelationship(target=Account.class, foreignKey="customerId", principalKey="id", id=77, name="Accounts")
                    Account accounts;
                    @FoundgineEntity(name="Account")
                    @FoundgineOrmEntity
                    public static class Account {
                        @FoundgineField(id=88, isPrimaryKey=true)
                        int id;
                        int customerId;
                        String name;
                    }
                }
                """);
        Path generated = root.resolve("generated");
        Path classes = root.resolve("classes");
        Files.createDirectories(generated);
        Files.createDirectories(classes);

        String cp = System.getProperty("java.class.path");
        int result =
                compiler.run(
                        null,
                        null,
                        null,
                        "-cp",
                        cp,
                        "-processorpath",
                        cp,
                        "-processor",
                        FoundgineAotProcessor.class.getName(),
                        "-Afoundgine.generated.package=fixture.generated",
                        "-Afoundgine.generated.name=GeneratedFoundgineMetadata",
                        "-s",
                        generated.toString(),
                        "-d",
                        classes.toString(),
                        source.toString());
        assertEquals(0, result);

        Path generatedFile =
                generated.resolve(
                        Path.of("fixture", "generated", "GeneratedFoundgineMetadata.java"));

        assertTrue(
                Files.exists(generatedFile),
                "Generated metadata source was not created: "
                        + generatedFile
                        + "\nGenerated directory contents:\n"
                        + Files.walk(generated)
                                .map(Path::toString)
                                .sorted()
                                .collect(java.util.stream.Collectors.joining("\n")));
        String text = Files.readString(generatedFile);
        assertTrue(text.contains("new EntityId("));
        assertTrue(text.contains("new FieldId(11L)"));
        assertTrue(text.contains("new FieldId(88L)"));
        assertTrue(text.contains("new AliasDeclaration(\"Client\", 95)"));
        assertTrue(text.contains("\"tenant\""));
        assertTrue(text.contains("new RelationshipId(77L)"));
        assertFalse(text.contains("FoundgineMetadataGenerator"));
        Path jpaModels = generated.resolve(Path.of("fixture", "generated", "GeneratedJpaModels.java"));
        assertTrue(Files.exists(jpaModels), "Generated direct-access JPA model source was not created");
        String jpaText = Files.readString(jpaModels);
        assertTrue(jpaText.contains("java.util.Set.of(") && jpaText.contains("\"id\")"),
                "generated model must carry its attribute set and identifier attribute");
        Path ormMaps = generated.resolve(Path.of("fixture", "generated", "GeneratedOrmMaps.java"));
        assertTrue(Files.exists(ormMaps), "Generated ORM entity map source was not created");
        String mapsText = Files.readString(ormMaps);
        assertTrue(mapsText.contains("Map.entry(\"Customer\", fixture.Fixture.class)"),
                "an @FoundgineEntity name backs the ORM entity when @FoundgineOrmEntity names none");
        assertTrue(jpaText.contains("new JpaEntityModel<>(fixture.Fixture.class"));
        assertTrue(jpaText.contains("new JpaEntityModel<>(fixture.Fixture.Account.class"));
        assertFalse(jpaText.contains("java.lang.reflect"));
        assertFalse(jpaText.contains("setAccessible"));
        assertTrue(jpaText.contains("e.getId()"));
        assertTrue(jpaText.contains("e.setId((int) v)"));
    }
    @Test
    void generatesAuthorizationDeclarationFromFluentCallsWithoutIrAnnotation() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path root = Files.createTempDirectory("foundgine-fluent-auth-test");
        Path source = root.resolve("ShopAuthorizationModel.java");
        Files.writeString(source, """
                package fixture;
                import com.foundgine.core.semantic.configuration.*;
                import com.foundgine.runtime.authorization.*;
                public final class ShopAuthorizationModel extends FoundgineModel {
                    public void configure(FoundgineModelRegistrar model) {
                        FoundgineAuthorization.authorization(model, ShopActor.class)
                            .claim(ShopActor::customerId, "customer_id")
                            .role("customer")
                                .readWhere(Customer.class, ShopActor::customerId, Customer::id)
                                .overrideReadNested(Customer.class)
                                .readNested(OrderLine.class)
                                .read(Product.class);
                        FoundgineAuthorization.authorization(model, ShopActor.class).role("manager")
                            .read(Customer.class).read(Product.class);
                    }
                    public record ShopActor(int customerId) {}
                    public static final class Customer { public int id() { return 0; } }
                    public static final class OrderLine {}
                    public static final class Product {}
                }
                """);
        Path generated = root.resolve("generated");
        Path classes = root.resolve("classes");
        Files.createDirectories(generated);
        Files.createDirectories(classes);
        String cp = System.getProperty("java.class.path");
        int result = compiler.run(null, null, null, "-cp", cp, "-processorpath", cp,
                "-processor", FoundgineAotProcessor.class.getName(), "-s", generated.toString(),
                "-d", classes.toString(), source.toString());
        assertEquals(0, result);
        Path generatedFile = generated.resolve(Path.of("fixture", "GeneratedShopAuthorizationDeclaration.java"));
        assertTrue(Files.exists(generatedFile));
        String generatedSource = Files.readString(generatedFile);
        assertTrue(generatedSource.contains("SCHEMA_VERSION = 1"),
                "declarations without field selections or capability conditions stay on schema version 1");
        assertTrue(generatedSource.contains("customer_id"));
        assertTrue(generatedSource.contains("ScalarType.INT32"));
        assertTrue(generatedSource.contains("OrderLine"));
        assertTrue(generatedSource.contains("manager"));
        assertFalse(generatedSource.contains(".Equal("),
                "the explicit nested override must replace the earlier conditional read");
        assertTrue(generatedSource.contains("NESTED"));
        assertTrue(generatedSource.contains("createAuthorizationModel"));
    }

    @Test
    void rejectsDuplicateEntityReadDeclarationsWithoutExplicitOverride() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path root = Files.createTempDirectory("foundgine-fluent-auth-duplicate-test");
        Path source = root.resolve("DuplicateAuthorizationModel.java");
        Files.writeString(source, """
                package fixture;
                import com.foundgine.core.semantic.configuration.*;
                import com.foundgine.runtime.authorization.*;
                public final class DuplicateAuthorizationModel extends FoundgineModel {
                    public void configure(FoundgineModelRegistrar model) {
                        FoundgineAuthorization.authorization(model, Actor.class).role("reader")
                            .read(Entity.class).read(Entity.class);
                    }
                    public static final class Actor {}
                    public static final class Entity {}
                }
                """);
        Path generated = root.resolve("generated");
        Path classes = root.resolve("classes");
        Files.createDirectories(generated);
        Files.createDirectories(classes);
        String cp = System.getProperty("java.class.path");
        int result = compiler.run(null, null, null, "-cp", cp, "-processorpath", cp,
                "-processor", FoundgineAotProcessor.class.getName(), "-s", generated.toString(),
                "-d", classes.toString(), source.toString());
        assertNotEquals(0, result, "duplicate declarations must not silently overwrite a grant");
    }

    @Test
    void extractsMutationFieldRelationshipAndCapabilityGrants() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path root = Files.createTempDirectory("foundgine-fluent-auth-grants-test");
        Path source = root.resolve("GrantAuthorizationModel.java");
        Files.writeString(source, """
                package fixture;
                import com.foundgine.core.semantic.configuration.*;
                import com.foundgine.runtime.authorization.*;
                public final class GrantAuthorizationModel extends FoundgineModel {
                    public void configure(FoundgineModelRegistrar model) {
                        FoundgineAuthorization.authorization(model, Actor.class).role("editor")
                            .read(Product.class)
                            .create(Product.class).update(Product.class).delete(Product.class)
                            .fieldRead(Product.class, Product::name)
                            .fieldWrite(Product.class, Product::name)
                            .relationshipRead(Product.class, Product::category)
                            .relationshipRead(Product.class, "categories")
                            .relationshipWrite(Product.class, Product::category)
                            .capability(Product.class, "Product.Publish");
                    }
                    public static final class Actor {}
                    public static final class Category {}
                    public static final class Product {
                        public String name() { return ""; }
                        public Category category() { return null; }
                    }
                }
                """);
        Path generated = root.resolve("generated");
        Path classes = root.resolve("classes");
        Files.createDirectories(generated);
        Files.createDirectories(classes);
        String cp = System.getProperty("java.class.path");
        int result = compiler.run(null, null, null, "-cp", cp, "-processorpath", cp,
                "-processor", FoundgineAotProcessor.class.getName(), "-s", generated.toString(),
                "-d", classes.toString(), source.toString());
        assertEquals(0, result);
        Path generatedFile = generated.resolve(Path.of("fixture", "GeneratedGrantAuthorizationDeclaration.java"));
        assertTrue(Files.exists(generatedFile));
        String generatedSource = Files.readString(generatedFile);
        assertTrue(generatedSource.contains("Operation.CREATE"));
        assertTrue(generatedSource.contains("Operation.UPDATE"));
        assertTrue(generatedSource.contains("\"categories\""), "semantic relationship names must be preserved by AOT extraction");
        assertTrue(generatedSource.contains("Operation.DELETE"));
        assertTrue(generatedSource.contains("Product.Publish"));
        // Member names are emitted in their semantic (PascalCase) form.
        assertTrue(generatedSource.contains("MemberGrant(\"Name\""));
        assertTrue(generatedSource.contains("MemberGrant(\"Category\""));
    }



    @Test
    void extractsFieldSelectionsIntoSchemaVersionTwoOnlyWhenUsed() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path root = Files.createTempDirectory("foundgine-fluent-field-selection-test");
        Path source = root.resolve("ShopAuthorizationModel.java");
        Files.writeString(source, """
                package fixture;
                import com.foundgine.core.semantic.configuration.*;
                import com.foundgine.runtime.authorization.*;
                public final class ShopAuthorizationModel extends FoundgineModel {
                    public void configure(FoundgineModelRegistrar model) {
                        FoundgineAuthorization.authorization(model, Actor.class).role("reader")
                            .fields(Customer.class, f -> f.excludeAll())
                            .fields(Customer.class, f -> f.include(Customer::id, Customer::name))
                            .read(Customer.class);
                    }
                    public static final class Actor {}
                    public static final class Customer {
                        public int id() { return 0; }
                        public String name() { return ""; }
                        public String email() { return ""; }
                    }
                }
                """);
        Path generated = Files.createDirectories(root.resolve("generated"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        String cp = System.getProperty("java.class.path");
        var errors = new java.io.StringWriter();
        int result = compiler.run(null, null, new java.io.PrintStream(new java.io.OutputStream() {
            @Override public void write(int b) { errors.write(b); }
        }), "-cp", cp, "-processorpath", cp, "-processor", FoundgineAotProcessor.class.getName(),
                "-s", generated.toString(), "-d", classes.toString(), source.toString());
        assertEquals(0, result, errors.toString());
        Path generatedFile = generated.resolve(Path.of("fixture", "GeneratedShopAuthorizationDeclaration.java"));
        String generatedSource = Files.readString(generatedFile);
        assertTrue(generatedSource.contains("SCHEMA_VERSION = 2"));
        assertTrue(generatedSource.contains("FieldMode.EXCLUDE_ALL"));
        assertTrue(generatedSource.contains("\"Id\""));
        assertTrue(generatedSource.contains("\"Name\""));
        assertFalse(generatedSource.contains("\"Email\""));
    }

    @Test
    void field_selection_without_a_selection_reset_fails_the_build() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path root = Files.createTempDirectory("foundgine-fluent-field-selection-invalid-test");
        Path source = root.resolve("InvalidAuthorizationModel.java");
        Files.writeString(source, """
                package fixture;
                import com.foundgine.core.semantic.configuration.*;
                import com.foundgine.runtime.authorization.*;
                public final class InvalidAuthorizationModel extends FoundgineModel {
                    public void configure(FoundgineModelRegistrar model) {
                        FoundgineAuthorization.authorization(model, Actor.class).role("reader")
                            .fields(Customer.class, f -> f.include(Customer::id))
                            .read(Customer.class);
                    }
                    public static final class Actor {}
                    public static final class Customer { public int id() { return 0; } }
                }
                """);
        Path generated = Files.createDirectories(root.resolve("generated"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        String cp = System.getProperty("java.class.path");
        var errors = new java.io.StringWriter();
        int result = compiler.run(null, null, new java.io.PrintStream(new java.io.OutputStream() {
            @Override public void write(int b) { errors.write(b); }
        }), "-cp", cp, "-processorpath", cp, "-processor", FoundgineAotProcessor.class.getName(),
                "-s", generated.toString(), "-d", classes.toString(), source.toString());
        assertNotEquals(0, result);
        assertTrue(errors.toString().contains("include(...) has no prior exclusion"), errors.toString());
    }

    private static final String CONDITION_MODEL = """
            package fixture;
            import com.foundgine.core.semantic.configuration.*;
            import com.foundgine.runtime.authorization.*;
            import java.time.Duration;
            public final class OrderAuthorizationModel extends FoundgineModel {
                public void configure(FoundgineModelRegistrar model) {
                    FoundgineAuthorization.authorization(model, Actor.class).claim(Actor::region, "region").role("customer")
                        .read(Order.class).update(Order.class)
                        .capability(Order.class, "Order.Cancel"%s);
                }
                public static final class Actor { public int region() { return 0; } }
                public static final class Order { public int region() { return 0; } }
            }
            """;

    private record Compiled(int result, Path classes, Path generated, String diagnostics) {}

    private static Compiled compileCondition(String lambda) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Path root = Files.createTempDirectory("foundgine-capability-condition-test");
        Path source = root.resolve("OrderAuthorizationModel.java");
        Files.writeString(source, CONDITION_MODEL.formatted(lambda));
        Path generated = Files.createDirectories(root.resolve("generated"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        String cp = System.getProperty("java.class.path");
        var errors = new java.io.StringWriter();
        int result = compiler.run(null, null, new java.io.PrintStream(new java.io.OutputStream() {
            @Override public void write(int b) { errors.write(b); }
        }), "-cp", cp, "-processorpath", cp, "-processor", FoundgineAotProcessor.class.getName(),
                "-s", generated.toString(), "-d", classes.toString(), source.toString());
        return new Compiled(result, classes, generated, errors.toString());
    }

    @Test
    void extractsCapabilityConditionsIntoAVersion3Declaration() throws Exception {
        var compiled = compileCondition(", c -> c.whenEquals(Actor::region, Order::region).validFor(Duration.ofMinutes(5)).requiresEvidence(\"amr\", \"mfa\")");
        assertEquals(0, compiled.result(), compiled.diagnostics());
        String source = Files.readString(compiled.generated().resolve(Path.of("fixture", "GeneratedOrderAuthorizationDeclaration.java")));
        assertTrue(source.contains("SCHEMA_VERSION = 3"));
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] {compiled.classes().toUri().toURL()}, getClass().getClassLoader())) {
            var declaration = (com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr)
                    loader.loadClass("fixture.GeneratedOrderAuthorizationDeclaration").getMethod("createDeclaration").invoke(null);
            assertEquals(3, declaration.schemaVersion());
            assertTrue(declaration.validate().isEmpty(), declaration.validate().toString());
            var condition = declaration.roles().get(0).grants().get(0).capabilityConditions().get(0);
            assertEquals("Order.Cancel", condition.capability());
            assertEquals(300L, condition.maxAgeSeconds());
            assertEquals("auth_time", condition.authTimeClaim());
            assertEquals("amr", condition.evidence().get(0).claimName());
            assertEquals("mfa", condition.evidence().get(0).value());
            assertNotNull(condition.predicate());
        }
    }

    @Test
    void aPlainCapabilityStillGeneratesAVersion1Declaration() throws Exception {
        var compiled = compileCondition("");
        assertEquals(0, compiled.result(), compiled.diagnostics());
        assertTrue(Files.readString(compiled.generated().resolve(Path.of("fixture", "GeneratedOrderAuthorizationDeclaration.java"))).contains("SCHEMA_VERSION = 1"));
    }

    @Test
    void unsupportedConditionFormsFailTheBuildInsteadOfBeingDropped() throws Exception {
        for (String lambda : new String[] {
                ", c -> { return c.validFor(Duration.ofMinutes(5)); }",
                ", c -> c.validFor(Duration.ofMinutes(minutes()))",
                ", c -> c.validFor(Duration.ofMinutes(0))",
                ", c -> c.validFor(Duration.ofMinutes(5)).validFor(Duration.ofMinutes(6))",
                ", c -> c.requiresEvidence(claimName())",
                ", c -> c.whenEquals(Actor::region, Order::region).whenEquals(Actor::region, Order::region)",
                ", c -> c.whenEquals(a -> a.region(), o -> o.region())",
                ", c -> c.unknownCondition()",
                ", java.util.function.Consumer.class.cast(null)" }) {
            var compiled = compileCondition(lambda);
            assertNotEquals(0, compiled.result(), "must not compile silently: " + lambda);
            assertTrue(compiled.diagnostics().contains("Foundgine fluent authorization generation failed"),
                    "the processor itself must reject: " + lambda + "\n" + compiled.diagnostics());
        }
    }
}
