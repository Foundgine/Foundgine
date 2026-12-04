package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.AuthorizationAccess;
import com.foundgine.core.abstractions.AuthorizationDecision;
import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;
import com.foundgine.core.abstractions.EntityId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

final class FoundgineCapabilityConditionTest {
    record Order(int customerId, int region) {}
    record Actor(int customerId, int region) {}

    static final class OrderModel extends FoundgineModelConfiguration<Order> {
        @Override public void configure(FoundgineModelBuilder<Order> model) { model.toEntity("Order"); }
    }

    static final class ShopModel extends FoundgineModel {
        private final Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions;
        ShopModel(Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions) { this.conditions = conditions; }
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(OrderModel.class);
            FoundgineAuthorization.authorization(model, Actor.class)
                    .claim(Actor::customerId, "customer_id").claim(Actor::region, "region")
                    .role("customer")
                        .readWhere(Order.class, Actor::customerId, Order::customerId)
                        .update(Order.class)
                        .capability(Order.class, "Order.Cancel", conditions);
        }
    }

    private static final Instant START = Instant.parse("2026-12-05T12:00:00Z");
    private static final AuthorizationOperationName CANCEL = new AuthorizationOperationName("Order.Cancel");
    private static final EntityId ORDER = EntityId.create("Order");

    private static AuthorizationIdentity identity(Map<String, String> extra, Map<String, Set<String>> many) {
        var claims = new HashMap<String, String>(extra);
        claims.put("customer_id", "42");
        return new AuthorizationIdentity(true, Set.of("customer"), claims, many);
    }

    private static AuthorizationDecision decide(Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions,
            AuthorizationIdentity identity, Instant now) {
        return FoundgineAuthorization.buildAuthorization(new ShopModel(conditions))
                .createPolicy(() -> identity, Clock.fixed(now, ZoneOffset.UTC))
                .getEntityAccess(ORDER, AuthorizationOperation.WRITE, CANCEL);
    }

    @Test
    void capability_predicate_narrows_the_entity_predicate() {
        var decision = decide(c -> c.whenEquals(Actor::region, Order::region), identity(Map.of("region", "3"), Map.of()), START);
        assertEquals(AuthorizationAccess.CONDITIONAL, decision.access());
        assertEquals(AuthorizationPredicateKind.AND, decision.predicate().kind());
    }

    @Test
    void capability_predicate_with_a_missing_claim_denies_every_row() {
        var decision = decide(c -> c.whenEquals(Actor::region, Order::region), identity(Map.of(), Map.of()), START);
        assertEquals(AuthorizationAccess.CONDITIONAL, decision.access());
        assertEquals(AuthorizationPredicateKind.CONSTANT, decision.predicate().right().kind());
        assertEquals("false", decision.predicate().right().value());
    }

    @Test
    void capability_is_effective_only_within_its_lifetime() {
        Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions = c -> c.validFor(Duration.ofMinutes(5));
        var identity = identity(Map.of("auth_time", Long.toString(START.minusSeconds(240).getEpochSecond())), Map.of());
        assertTrue(decide(conditions, identity, START).isAllowed());
        assertFalse(decide(conditions, identity, START.plusSeconds(120)).isAllowed());
    }

    @Test
    void missing_malformed_or_future_authentication_time_denies_the_capability() {
        Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions = c -> c.validFor(Duration.ofMinutes(5));
        assertFalse(decide(conditions, identity(Map.of(), Map.of()), START).isAllowed());
        assertFalse(decide(conditions, identity(Map.of("auth_time", "yesterday"), Map.of()), START).isAllowed());
        assertFalse(decide(conditions, identity(Map.of("auth_time", Long.toString(START.plusSeconds(3600).getEpochSecond())), Map.of()), START).isAllowed());
    }

    @Test
    void evidence_claim_must_be_present_and_match_the_required_value() {
        Consumer<FoundgineCapabilityBuilder<Actor, Order>> conditions = c -> c.requiresEvidence("amr", "mfa");
        assertFalse(decide(conditions, identity(Map.of(), Map.of()), START).isAllowed());
        assertFalse(decide(conditions, identity(Map.of(), Map.of("amr", Set.of("pwd"))), START).isAllowed());
        assertTrue(decide(conditions, identity(Map.of(), Map.of("amr", Set.of("pwd", "mfa"))), START).isAllowed());
        assertTrue(decide(conditions, identity(Map.of("amr", "mfa"), Map.of()), START).isAllowed());
    }

    @Test
    void anonymous_callers_are_denied() {
        var anonymous = new AuthorizationIdentity(false, Set.of("customer"), Map.of());
        assertFalse(decide(c -> c.requiresEvidence("amr"), anonymous, START).isAllowed());
        assertFalse(decide(c -> c.requiresEvidence("amr"), null, START).isAllowed());
    }

    @Test
    void invalid_declarations_fail_when_the_model_is_built() {
        assertThrows(IllegalArgumentException.class, () -> FoundgineAuthorization.buildAuthorization(new ShopModel(c -> c.validFor(Duration.ZERO))));
        assertThrows(IllegalStateException.class, () -> FoundgineAuthorization.buildAuthorization(new ShopModel(c -> c.validFor(Duration.ofMinutes(1)).validFor(Duration.ofMinutes(2)))));
    }
}
