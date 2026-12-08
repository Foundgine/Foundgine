package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.*;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.CapabilityCondition;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.Evidence;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIrJson;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Java implementation for the corresponding Foundgine CapabilityConditionIrTests (IR schema version 3). */
final class CapabilityConditionIrTest {
    static final class Order {}

    private static CapabilityCondition condition(Long maxAge, String claim, String evidenceValue) {
        return new CapabilityCondition("Order.Cancel", null, maxAge, claim,
                evidenceValue == null ? List.of() : List.of(new Evidence("amr", evidenceValue)));
    }

    private static AuthorizationDeclarationIr declaration(int version, CapabilityCondition... conditions) {
        return new AuthorizationDeclarationIr(version, "ShopActor",
                List.of(new Claim("CustomerId", "customer_id", ScalarType.INT32)),
                List.of(new Entity("Order", Order.class.getName())),
                List.of(new Role("customer", List.of(new Grant("Order", List.of(Operation.READ, Operation.UPDATE), Scope.ROOT,
                        null, List.of(), List.of(), List.of("Order.Cancel"), List.of(conditions))))), List.of());
    }

    @Test
    void conditions_require_schema_version_3() {
        assertFalse(declaration(1, condition(300L, "auth_time", "mfa")).validate().isEmpty());
        assertFalse(declaration(2, condition(300L, "auth_time", "mfa")).validate().isEmpty());
        assertTrue(declaration(AuthorizationDeclarationIr.CAPABILITY_CONDITIONS_SCHEMA_VERSION, condition(300L, "auth_time", "mfa")).validate().isEmpty());
        assertFalse(declaration(4).validate().isEmpty());
    }

    @Test
    void undeclared_capability_non_positive_lifetime_and_missing_claim_are_rejected() {
        var undeclared = new CapabilityCondition("Order.Refund", null, 300L, "auth_time", List.of());
        assertFalse(declaration(3, undeclared).validate().isEmpty());
        assertFalse(declaration(3, condition(0L, "auth_time", "mfa")).validate().isEmpty());
        assertFalse(declaration(3, condition(300L, null, "mfa")).validate().isEmpty());
        assertFalse(declaration(3, new CapabilityCondition("Order.Cancel", null, null, null, List.of(new Evidence(" ", null)))).validate().isEmpty());
        assertFalse(declaration(3, condition(300L, "auth_time", null), condition(300L, "auth_time", null)).validate().isEmpty());
    }

    private static final String JSON = """
            {"schemaVersion":3,"actorType":"ShopActor","claims":[{"member":"CustomerId","claimName":"customer_id","scalarType":"int32"}],
             "entities":[{"semanticId":"Order","sourceType":"%s"}],
             "roles":[{"name":"customer","grants":[{"entityId":"Order","operations":["read"],"scope":"root","capabilities":["Order.Cancel"]%s}]}],
             "overlays":[]}
            """;
    private static final String CONDITIONS = ",\"capabilityConditions\":[{\"capability\":\"Order.Cancel\",\"maxAgeSeconds\":300,"
            + "\"authTimeClaim\":\"auth_time\",\"evidence\":[{\"claim\":\"amr\",\"value\":\"mfa\"}]}]";

    @Test
    void json_reader_round_trips_conditions() {
        var ir = AuthorizationDeclarationIrJson.deserialize(JSON.formatted(Order.class.getName(), CONDITIONS));
        var condition = ir.roles().get(0).grants().get(0).capabilityConditions().get(0);
        assertEquals(300L, condition.maxAgeSeconds());
        assertEquals("auth_time", condition.authTimeClaim());
        assertEquals(new Evidence("amr", "mfa"), condition.evidence().get(0));
        assertTrue(ir.validate().isEmpty());
    }

    @Test
    void json_reader_reads_a_field_selection_alongside_conditions() {
        var json = JSON.formatted(Order.class.getName(), CONDITIONS + ",\"fieldSelection\":{\"mode\":\"excludeAll\",\"except\":[\"Id\"]}");
        var grant = AuthorizationDeclarationIrJson.deserialize(json).roles().get(0).grants().get(0);
        assertEquals(FieldMode.EXCLUDE_ALL, grant.fieldSelection().mode());
        assertEquals(List.of("Id"), grant.fieldSelection().except());
        assertEquals(1, grant.capabilityConditions().size());
    }

    @Test
    void narrowing_keeps_the_stricter_lifetime_and_all_evidence() {
        var left = declaration(3, condition(600L, "auth_time", "mfa")).roles().get(0);
        var right = new Role("limited", declaration(3, condition(300L, "auth_time", "hwk")).roles().get(0).grants());
        var ir = new AuthorizationDeclarationIr(3, "ShopActor", declaration(3).claims(), declaration(3).entities(),
                List.of(left, right), List.of(new Overlay(OverlayOperation.NARROW, "customer", "limited")));
        var resolved = ir.resolveOverlays().roles().stream().filter(r -> r.name().equals("customer")).findFirst().orElseThrow()
                .grants().get(0).capabilityConditions().get(0);
        assertEquals(300L, resolved.maxAgeSeconds());
        assertEquals(2, resolved.evidence().size());
    }

    @Test
    void narrowing_lifetimes_measured_from_different_claims_drops_the_capability() {
        var left = declaration(3, condition(600L, "auth_time", null)).roles().get(0);
        var right = new Role("limited", declaration(3, condition(300L, "iat", null)).roles().get(0).grants());
        var ir = new AuthorizationDeclarationIr(3, "ShopActor", declaration(3).claims(), declaration(3).entities(),
                List.of(left, right), List.of(new Overlay(OverlayOperation.NARROW, "customer", "limited")));
        var grant = ir.resolveOverlays().roles().stream().filter(r -> r.name().equals("customer")).findFirst().orElseThrow().grants().get(0);
        assertTrue(grant.capabilities().isEmpty());
        assertTrue(grant.capabilityConditions().isEmpty());
    }

    @Test
    void narrowing_one_sided_condition_is_kept() {
        var left = declaration(3, condition(300L, "auth_time", "mfa")).roles().get(0);
        var right = new Role("limited", declaration(3).roles().get(0).grants());
        var ir = new AuthorizationDeclarationIr(3, "ShopActor", declaration(3).claims(), declaration(3).entities(),
                List.of(left, right), List.of(new Overlay(OverlayOperation.NARROW, "customer", "limited")));
        var grant = ir.resolveOverlays().roles().stream().filter(r -> r.name().equals("customer")).findFirst().orElseThrow().grants().get(0);
        assertEquals(1, grant.capabilityConditions().size());
    }

    // The dropped-condition risk: a generated model must enforce the conditions it was given.
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static AuthorizationIdentity identity(long authTime, String... amr) {
        return new AuthorizationIdentity(true, Set.of("customer"),
                Map.of("customer_id", "42", "auth_time", Long.toString(authTime)), Map.of("amr", Set.of(amr)));
    }
    private static com.foundgine.core.abstractions.AuthorizationDecision decide(AuthorizationIdentity identity) {
        var ir = AuthorizationDeclarationIrJson.deserialize(JSON.formatted(Order.class.getName(), CONDITIONS)
                .replace("\"operations\":[\"read\"]", "\"operations\":[\"read\",\"update\"]"));
        var model = FoundgineAuthorizationModel.fromGeneratedDeclaration(ir, Map.of(Order.class.getName(), Order.class));
        var policy = model.createPolicy(() -> identity, Clock.fixed(NOW, ZoneOffset.UTC));
        return policy.getEntityAccess(EntityId.create("Order"), AuthorizationOperation.WRITE, new AuthorizationOperationName("Order.Cancel"));
    }

    @Test
    void generated_model_enforces_lifetime_and_evidence_from_the_ir() {
        assertNotEquals(com.foundgine.core.abstractions.AuthorizationDecision.DENIED, decide(identity(NOW.getEpochSecond() - 60, "mfa")));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.DENIED, decide(identity(NOW.getEpochSecond() - 3600, "mfa")));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.DENIED, decide(identity(NOW.getEpochSecond() - 60, "pwd")));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.DENIED, decide(identity(NOW.getEpochSecond() - 60)));
    }
}
