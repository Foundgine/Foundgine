package com.foundgine.core.semantic;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;

import org.junit.jupiter.api.Test;

/** Mirrors the contract-fingerprint portion of SemanticModelFingerprintTests.cs. */
class SemanticModelFingerprintParityTest {
    @Test
    void fingerprintIsStableWhenDeclarationsAreReordered() {
        var first = buildModel(false);
        var second = buildModel(true);
        assertEquals(first.contractFingerprint(), second.contractFingerprint());
    }

    @Test
    void fingerprintChangesWhenSemanticContractChanges() {
        var first = buildModel(false);
        var changed =
                new SemanticModelBuilder()
                        .entity(
                                EntityId.create("Product"),
                                "Product",
                                e ->
                                        e.identity(FieldId.create("Product", "Id"), "Id")
                                                .field(
                                                        FieldId.create("Product", "Name"),
                                                        "Name",
                                                        String.class)
                                                .field(
                                                        FieldId.create("Product", "Price"),
                                                        "Price",
                                                        Double.class)
                                                .field(
                                                        FieldId.create("Product", "Sku"),
                                                        "Sku",
                                                        String.class))
                        .build();
        assertNotEquals(first.contractFingerprint(), changed.contractFingerprint());
    }

    @Test
    void fingerprintChangesWhenAliasChanges() {
        var first =
                new SemanticModelBuilder()
                        .entity(
                                EntityId.create("Product"),
                                "Product",
                                e ->
                                        e.identity(FieldId.create("Product", "Id"), "Id")
                                                .field(
                                                        FieldId.create("Product", "Name"),
                                                        "Name",
                                                        String.class)
                                                .fieldAlias(
                                                        FieldId.create("Product", "Name"),
                                                        "DisplayName"))
                        .build();
        var changed =
                new SemanticModelBuilder()
                        .entity(
                                EntityId.create("Product"),
                                "Product",
                                e ->
                                        e.identity(FieldId.create("Product", "Id"), "Id")
                                                .field(
                                                        FieldId.create("Product", "Name"),
                                                        "Name",
                                                        String.class)
                                                .fieldAlias(
                                                        FieldId.create("Product", "Name"),
                                                        "ProductName"))
                        .build();
        assertNotEquals(first.contractFingerprint(), changed.contractFingerprint());
    }

    @Test
    void fingerprintIsLowercaseSha256() {
        var fingerprint = buildModel(false).contractFingerprint();
        assertEquals(64, fingerprint.length());
        assertTrue(fingerprint.matches("^[0-9a-f]{64}$"));
    }

    // Same simple name, different members: the members must be part of the contract.
    static final class V1 { enum Status { OPEN, CLOSED } }
    static final class Added { enum Status { OPEN, CLOSED, ARCHIVED } }
    static final class Renamed { enum Status { OPEN, SHUT } }
    static final class Reordered { enum Status { CLOSED, OPEN } }

    @Test
    void fingerprintChangesWhenAnEnumMemberIsAddedOrRenamed() {
        var base = enumModel(V1.Status.class);
        assertNotEquals(base.contractFingerprint(), enumModel(Added.Status.class).contractFingerprint());
        assertNotEquals(base.contractFingerprint(), enumModel(Renamed.Status.class).contractFingerprint());
    }

    @Test
    void fingerprintIsStableWhenEnumMembersAreReordered() {
        assertEquals(
                enumModel(V1.Status.class).contractFingerprint(),
                enumModel(Reordered.Status.class).contractFingerprint());
    }

    @Test
    void fingerprintSeesEnumMembersInsideArrays() {
        assertNotEquals(
                enumModel(V1.Status[].class).contractFingerprint(),
                enumModel(Added.Status[].class).contractFingerprint());
    }

    @Test
    void enumTypeKeepsDistinctSortedMembers() {
        var type = new SemanticType.EnumType("Status", java.util.List.of("b", "a", "b", "C"));
        assertEquals(java.util.List.of("C", "a", "b"), type.members());
        assertEquals(type, new SemanticType.EnumType("Status", java.util.List.of("C", "b", "a")));
        assertNotEquals(type, new SemanticType.EnumType("Status", java.util.List.of("C", "a")));
        assertEquals(java.util.List.of("CLOSED", "OPEN"), ((SemanticType.EnumType) SemanticType.fromClass(V1.Status.class)).members());
    }

    /** Numerically equal constraint bounds must not depend on BigDecimal scale (the C# encoder prints the same text). */
    @Test
    void fingerprintIgnoresDecimalScaleInConstraints() {
        assertEquals(
                rangeModel(new java.math.BigDecimal("1.50"), new java.math.BigDecimal("100")).contractFingerprint(),
                rangeModel(new java.math.BigDecimal("1.5"), new java.math.BigDecimal("1E+2")).contractFingerprint());
        assertNotEquals(
                rangeModel(new java.math.BigDecimal("1.5"), new java.math.BigDecimal("100")).contractFingerprint(),
                rangeModel(new java.math.BigDecimal("1.5"), new java.math.BigDecimal("10")).contractFingerprint());
    }

    /** Cross-SDK golden value: the C# test {@code Cross_sdk_golden_fingerprint_is_pinned} builds the same model and pins the same hash.
     * Java treats every non-primitive as nullable, which is why the C# side uses {@code T?} for its nullable scalars; only
     * {@code Quantity} (int) is non-null. The enum name {@code Status} is part of the fingerprint, so do not rename it. */
    @Test
    void crossSdkGoldenFingerprint() {
        var price = FieldId.create("Product", "Price");
        var name = FieldId.create("Product", "Name");
        var model =
                new SemanticModelBuilder()
                        .entity(
                                EntityId.create("Product"),
                                "Product",
                                e ->
                                        e.identity(FieldId.create("Product", "Id"), "Id")
                                                .field(name, "Name", String.class)
                                                .field(
                                                        price,
                                                        "Price",
                                                        java.math.BigDecimal.class,
                                                        null,
                                                        (byte) (SemanticFieldCapabilities.DEFAULT
                                                                | SemanticFieldCapabilities.WRITABLE))
                                                .field(FieldId.create("Product", "Status"), "Status", Status.class)
                                                .field(FieldId.create("Product", "Active"), "Active", Boolean.class)
                                                .field(FieldId.create("Product", "CreatedAt"), "CreatedAt", java.time.Instant.class)
                                                .field(FieldId.create("Product", "Quantity"), "Quantity", int.class)
                                                .field(FieldId.create("Product", "Tags"), "Tags", String[].class)
                                                .constraint(
                                                        price,
                                                        SemanticConstraint.range(
                                                                new java.math.BigDecimal("1.5"),
                                                                new java.math.BigDecimal("100")))
                                                .fieldAlias(name, "DisplayName", 90)
                                                .fieldAlias(name, "Title"))
                        .build();
        assertEquals("6016e2b8aa95a00cc9c875b2ee5addd5440bd8bf66a5cae36eb2b7165c93bf32", model.contractFingerprint());
    }

    /** Member names are deliberately C#-cased: the enum members are part of the contract. */
    enum Status { Open, Closed }

    private static SemanticModel rangeModel(java.math.BigDecimal min, java.math.BigDecimal max) {
        var price = FieldId.create("Product", "Price");
        return new SemanticModelBuilder()
                .entity(
                        EntityId.create("Product"),
                        "Product",
                        e ->
                                e.identity(FieldId.create("Product", "Id"), "Id")
                                        .field(price, "Price", Double.class)
                                        .constraint(price, SemanticConstraint.range(min, max)))
                .build();
    }

    /** Pins the canonical encoding of an enum field so it cannot change by accident.
     * The expected value was derived independently of this code from the encoding described in
     * docs/SEMANTIC-MODEL-VERSIONING.md (unsigned ids, C# casing for booleans and scalar kinds). */
    @Test
    void enumFingerprintEncodingIsPinned() {
        assertEquals(
                "2a9b211445eaceadfebb154b3ea44f0806cc4bfe6a2f71ca1a246a29492b62ff",
                enumModel(V1.Status.class).contractFingerprint());
    }

    private static SemanticModel enumModel(Class<?> statusType) {
        return new SemanticModelBuilder()
                .entity(
                        EntityId.create("Product"),
                        "Product",
                        e ->
                                e.identity(FieldId.create("Product", "Id"), "Id")
                                        .field(FieldId.create("Product", "Name"), "Name", String.class)
                                        .field(FieldId.create("Product", "Status"), "Status", statusType))
                .build();
    }

    private static SemanticModel buildModel(boolean reordered) {
        return new SemanticModelBuilder()
                .entity(
                        EntityId.create("Product"),
                        "Product",
                        e -> {
                            e.identity(FieldId.create("Product", "Id"), "Id");
                            if (reordered) {
                                e.field(FieldId.create("Product", "Price"), "Price", Double.class);
                                e.field(FieldId.create("Product", "Name"), "Name", String.class);
                            } else {
                                e.field(FieldId.create("Product", "Name"), "Name", String.class);
                                e.field(FieldId.create("Product", "Price"), "Price", Double.class);
                            }
                        })
                .build();
    }
}
