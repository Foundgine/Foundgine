package com.foundgine.runtime.authorization;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.AuthorizationAccess;
import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.abstractions.RelationshipId;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelBuilder;
import com.foundgine.core.semantic.configuration.FoundgineModelConfiguration;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIrJson;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

final class ClaimFormatsTest {
    record Lot(int id, int warehouseId, long batchNo, UUID region, String site, Object other) {}
    record Actor(int tenantId) {}

    static final class LotModel extends FoundgineModelConfiguration<Lot> {
        @Override public void configure(FoundgineModelBuilder<Lot> model) { model.toEntity("Lot"); }
    }

    static final class ShopModel extends FoundgineModel {
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(LotModel.class);
            FoundgineAuthorization.authorization(model, Actor.class)
                    .claim(Actor::tenantId, "tenant_id")
                    .claimScope(Lot.class, "warehouse", Lot::warehouseId)
                    .claimScope(Lot.class, "batch", Lot::batchNo, 3)
                    .claimScope(Lot.class, "region", Lot::region)
                    .claimScope(Lot.class, "site", Lot::site)
                    .readOnlyWhen("scope", "read-only")
                    .role("manager")
                        .read(Lot.class)
                        .update(Lot.class)
                        .capability(Lot.class, "Lot.Reconcile", c -> c
                                .requiresEvidenceFormat("reason", null, 8, 240)
                                .requiresEvidenceFormat("change_ticket", "^CHG-\\d{4,}$"));
        }
    }

    private static final FoundgineAuthorizationModel MODEL = FoundgineAuthorization.buildAuthorization(new ShopModel());
    private static final EntityId LOT = EntityId.create("Lot");
    private static final AuthorizationOperationName RECONCILE = new AuthorizationOperationName("Lot.Reconcile");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T00:00:00Z"), ZoneOffset.UTC);

    private static String ids(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(Integer::toString).collect(Collectors.joining(","));
    }

    @Test void scope_claims_are_validated_by_member_type_and_value_count() {
        assertArrayEquals(new int[] {12, 13}, (int[]) MODEL.validateClaim("warehouse", "12, 13,12").value());
        assertFalse(MODEL.validateClaim("warehouse", "0").valid());
        assertFalse(MODEL.validateClaim("warehouse", "-3").valid());
        assertFalse(MODEL.validateClaim("warehouse", "+3").valid());
        assertFalse(MODEL.validateClaim("warehouse", "12,not-an-id").valid());
        assertFalse(MODEL.validateClaim("warehouse", "99999999999").valid());
        assertFalse(MODEL.validateClaim("warehouse", " , ").valid());
        assertFalse(MODEL.validateClaim("warehouse", ids(65)).valid());
        assertTrue(MODEL.validateClaim("warehouse", ids(64)).valid());
        assertTrue(MODEL.validateClaim("batch", "1,2,3").valid());
        assertFalse(MODEL.validateClaim("batch", "1,2,3,4").valid());
        assertArrayEquals(new long[] {5_000_000_000L}, (long[]) MODEL.validateClaim("batch", "5000000000").value());
        UUID id = UUID.randomUUID();
        assertArrayEquals(new UUID[] {id}, (UUID[]) MODEL.validateClaim("region", id.toString()).value());
        assertFalse(MODEL.validateClaim("region", "not-a-guid").valid());
        assertArrayEquals(new String[] {"north", "south"}, (String[]) MODEL.validateClaim("site", "north, south").value());
    }

    @Test void evidence_claims_are_validated_by_pattern_and_length() {
        assertTrue(MODEL.validateClaim("reason", "Quarterly cycle count discrepancy").valid());
        assertFalse(MODEL.validateClaim("reason", "short").valid());
        assertFalse(MODEL.validateClaim("reason", "x".repeat(241)).valid());
        assertTrue(MODEL.validateClaim("change_ticket", "CHG-4821").valid());
        assertFalse(MODEL.validateClaim("change_ticket", "CHG-12").valid());
        assertFalse(MODEL.validateClaim("change_ticket", "CHG-4821\nx").valid());
        assertEquals("Does not match the required format.", MODEL.validateClaim("change_ticket", "nope").reason());
        assertNull(MODEL.validateClaim("not_a_model_claim", "x"));
    }

    @Test void model_lists_claims_it_acts_on() {
        assertEquals(List.of("batch", "region", "site", "warehouse"), MODEL.scopeClaims());
        assertEquals(List.of("scope"), MODEL.readOnlyClaims());
        assertEquals(List.of("change_ticket", "reason"), MODEL.evidenceClaims());
    }

    private static AuthorizationIdentity manager(Map<String, String> extra) {
        var claims = new java.util.HashMap<String, String>(extra);
        claims.put("tenant_id", "1");
        return new AuthorizationIdentity(true, Set.of("manager"), claims);
    }

    @Test void claim_scope_narrows_writes_as_well_as_reads() {
        var policy = MODEL.createPolicy(() -> manager(Map.of("warehouse", "12,13")), CLOCK);
        assertEquals(policy.getPredicate(LOT, AuthorizationOperation.READ),
                policy.getPredicate(LOT, AuthorizationOperation.WRITE));
    }

    @Test void claim_scope_narrows_reads_and_malformed_claim_denies_every_row() {
        var narrowed = MODEL.createPolicy(() -> manager(Map.of("warehouse", "12,13")), CLOCK)
                .getPredicate(LOT, AuthorizationOperation.READ);
        assertEquals(AuthorizationPredicateKind.OR, narrowed.kind());
        assertNull(MODEL.createPolicy(() -> manager(Map.of()), CLOCK).getPredicate(LOT, AuthorizationOperation.READ));
        var malformed = MODEL.createPolicy(() -> manager(Map.of("warehouse", "12,not-an-id")), CLOCK)
                .getPredicate(LOT, AuthorizationOperation.READ);
        assertEquals("false", malformed.value());
        var empty = MODEL.createPolicy(() -> manager(Map.of("warehouse", " ")), CLOCK)
                .getPredicate(LOT, AuthorizationOperation.READ);
        assertEquals("false", empty.value());
    }

    @Test void allow_lists_intersect_with_claim_and_empty_list_denies_every_row() {
        var host = MODEL.createPolicy("manager", Map.of("tenant_id", "1"), Map.of("warehouse", "12,13"),
                Map.of("WAREHOUSE", List.of("13", "14")), false, CLOCK).getPredicate(LOT, AuthorizationOperation.READ);
        assertEquals(AuthorizationPredicateKind.EQUAL, host.kind());
        assertEquals("13", host.right().value());
        var none = MODEL.createPolicy("manager", Map.of("tenant_id", "1"), null,
                Map.of("warehouse", List.<String>of()), false, CLOCK).getPredicate(LOT, AuthorizationOperation.READ);
        assertEquals("false", none.value());
    }

    @Test void undeclared_allow_list_name_is_rejected() {
        assertThrows(IllegalArgumentException.class, () -> MODEL.createPolicy("manager", Map.of("tenant_id", "1"), null,
                Map.of("warehose", List.of("12")), false, CLOCK));
    }

    @Test void identity_claims_cannot_be_replaced_by_extra_claims() {
        var policy = MODEL.createPolicy("manager", Map.of("tenant_id", "1"),
                Map.of("tenant_id", "2", "role", "admin", "warehouse", "7"), null, false, CLOCK);
        assertTrue(policy.canAccessEntity(LOT));
        assertEquals("7", policy.getPredicate(LOT, AuthorizationOperation.READ).right().value());
    }

    @Test void read_only_claim_or_flag_denies_every_write() {
        assertTrue(MODEL.createPolicy(() -> manager(Map.of()), CLOCK).canWriteEntity(LOT));
        var byClaim = MODEL.createPolicy(() -> manager(Map.of("SCOPE", "Read-Only")), CLOCK);
        assertTrue(byClaim.canAccessEntity(LOT));
        assertFalse(byClaim.canWriteEntity(LOT));
        assertFalse(byClaim.canWriteField(LOT, FieldId.create("Lot", "id")));
        assertFalse(byClaim.canWriteRelationship(LOT, RelationshipId.create("Lot", "warehouse")));
        assertFalse(byClaim.getEntityAccess(LOT, AuthorizationOperation.WRITE).isAllowed());
        assertFalse(MODEL.createPolicy("manager", Map.of("tenant_id", "1"), null, null, true, CLOCK).canWriteEntity(LOT));
    }

    @Test void malformed_evidence_does_not_supply_named_operation() {
        assertTrue(MODEL.createPolicy(() -> manager(Map.of("reason", "Quarterly cycle count",
                "change_ticket", "CHG-4821")), CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE).isAllowed());
        assertFalse(MODEL.createPolicy(() -> manager(Map.of("reason", "short",
                "change_ticket", "CHG-4821")), CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE).isAllowed());
        assertFalse(MODEL.createPolicy(() -> manager(Map.of("reason", "Quarterly cycle count",
                "change_ticket", "CHG-12")), CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE).isAllowed());
        var many = new AuthorizationIdentity(true, Set.of("manager"),
                Map.of("tenant_id", "1", "reason", "Quarterly cycle count"),
                Map.of("change_ticket", Set.of("nope", "CHG-4821")));
        assertTrue(MODEL.createPolicy(() -> many, CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE).isAllowed());
    }

    @Test void claim_scope_narrows_named_operation_too() {
        var claims = Map.of("reason", "Quarterly cycle count", "change_ticket", "CHG-4821", "warehouse", "12");
        var decision = MODEL.createPolicy(() -> manager(claims), CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE);
        assertEquals(AuthorizationAccess.CONDITIONAL, decision.access());
        assertEquals("12", decision.predicate().right().value());
        var noScope = MODEL.createPolicy(() -> manager(Map.of("reason", "Quarterly cycle count",
                "change_ticket", "CHG-4821")), CLOCK)
                .getEntityAccess(LOT, AuthorizationOperation.WRITE, RECONCILE);
        assertEquals(AuthorizationAccess.ALLOWED, noScope.access());
    }

    @Test void pathological_pattern_fails_closed_inside_time_budget() {
        long start = System.nanoTime();
        assertFalse(ClaimFormats.matches("^(a+)+$", "a".repeat(40) + "!"));
        assertTrue(System.nanoTime() - start < 2_000_000_000L);
        assertFalse(ClaimFormats.matches("(", "x"));
    }

    @Test void claim_scopes_are_validated_when_declared_and_can_target_ungranted_entities() {
        class NoGrant extends FoundgineModel {
            @Override public void configure(FoundgineModelRegistrar model) {
                model.configure(LotModel.class);
                FoundgineAuthorization.authorization(model, Actor.class).claimScope(Lot.class, "warehouse", Lot::warehouseId);
            }
        }
        assertEquals(List.of("warehouse"), FoundgineAuthorization.buildAuthorization(new NoGrant()).scopeClaims());

        class Duplicate extends FoundgineModel {
            @Override public void configure(FoundgineModelRegistrar model) {
                model.configure(LotModel.class);
                var builder = FoundgineAuthorization.authorization(model, Actor.class);
                builder.claimScope(Lot.class, "warehouse", Lot::warehouseId);
                builder.claimScope(Lot.class, "warehouse", Lot::warehouseId);
            }
        }
        assertThrows(IllegalStateException.class, () -> FoundgineAuthorization.buildAuthorization(new Duplicate()));

        class Unsupported extends FoundgineModel {
            @Override public void configure(FoundgineModelRegistrar model) {
                model.configure(LotModel.class);
                FoundgineAuthorization.authorization(model, Actor.class).claimScope(Lot.class, "x", Lot::other);
            }
        }
        assertThrows(IllegalStateException.class, () -> FoundgineAuthorization.buildAuthorization(new Unsupported()));
    }

    @Test void evidence_format_round_trips_through_ir_and_generated_model() {
        String json = """
                {"schemaVersion":3,"actorType":"Actor","claims":[{"member":"TenantId","claimName":"tenant_id","scalarType":"int32"}],
                 "entities":[{"semanticId":"Lot","sourceType":"Lot"}],
                 "roles":[{"name":"manager","grants":[{"entityId":"Lot","operations":["read","update"],"scope":"root","capabilities":["Lot.Audit"],
                   "capabilityConditions":[{"capability":"Lot.Audit","evidence":[{"claim":"audit_ref","pattern":"^R-\\\\d+$","minLength":3,"maxLength":12}]}]}]}],
                 "overlays":[]}
                """;
        var ir = AuthorizationDeclarationIrJson.deserialize(json);
        var evidence = ir.roles().get(0).grants().get(0).capabilityConditions().get(0).evidence().get(0);
        assertEquals(new AuthorizationDeclarationIr.Evidence("audit_ref", null, "^R-\\d+$", 3, 12), evidence);
        assertTrue(ir.validate().isEmpty());
        var model = FoundgineAuthorizationModel.fromGeneratedDeclaration(ir, Map.of("Lot", Lot.class))
                .withClaimScope(Lot.class, "region_id", "WarehouseId", 3).withReadOnlyWhen("scope", "read-only");
        assertTrue(model.validateClaim("audit_ref", "R-123").valid());
        assertFalse(model.validateClaim("audit_ref", "X-123").valid());
        assertFalse(model.validateClaim("audit_ref", "R-1234567890123").valid());
        assertArrayEquals(new int[] {1, 2, 3}, (int[]) model.validateClaim("region_id", "1,2,3").value());
        assertFalse(model.validateClaim("region_id", "1,2,3,4").valid());
        assertFalse(model.validateClaim("region_id", "abc").valid());
    }

    @Test void malformed_or_inverted_format_is_rejected_by_ir() {
        String template = """
                {"schemaVersion":3,"actorType":"Actor","claims":[],"entities":[{"semanticId":"Lot","sourceType":"Lot"}],
                 "roles":[{"name":"m","grants":[{"entityId":"Lot","operations":["read"],"scope":"root","capabilities":["C"],
                   "capabilityConditions":[{"capability":"C","evidence":[{"claim":"a",%s}]}]}]}],"overlays":[]}
                """;
        assertFalse(AuthorizationDeclarationIrJson.deserialize(template.formatted("\"pattern\":\"(\"")).validate().isEmpty());
        assertFalse(AuthorizationDeclarationIrJson.deserialize(template.formatted("\"minLength\":5,\"maxLength\":2")).validate().isEmpty());
        assertFalse(AuthorizationDeclarationIrJson.deserialize(template.formatted("\"minLength\":-1")).validate().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> AuthorizationDeclarationIrJson.deserialize(template.formatted("\"minLength\":\"3\"")));
    }
}
