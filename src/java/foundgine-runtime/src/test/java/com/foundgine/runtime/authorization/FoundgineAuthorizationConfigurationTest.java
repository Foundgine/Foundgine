package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationAccess;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class FoundgineAuthorizationConfigurationTest {
    record Customer(int id) {}
    record Order(int customerId) {}
    record Actor(int customerId) {}
    record Category(String name) {}
    record Product(String name, Category category) {}

    static final class CustomerModel extends FoundgineModelConfiguration<Customer> {
        @Override public void configure(FoundgineModelBuilder<Customer> model) { model.toEntity("Customer"); }
    }
    static final class OrderModel extends FoundgineModelConfiguration<Order> {
        @Override public void configure(FoundgineModelBuilder<Order> model) { model.toEntity("Order"); }
    }
    static final class ProductModel extends FoundgineModelConfiguration<Product> {
        @Override public void configure(FoundgineModelBuilder<Product> model) {
            model.toEntity("Product");
            model.hasRelationship(Product::category).to(Category.class);
        }
    }
    static final class WriterModel extends FoundgineModel {
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(ProductModel.class);
            FoundgineAuthorization.authorization(model, Actor.class).role("writer")
                    .create(Product.class).update(Product.class).delete(Product.class)
                    .fieldRead(Product.class, Product::name).fieldWrite(Product.class, Product::name)
                    .relationshipRead(Product.class, Product::category).relationshipWrite(Product.class, Product::category)
                    .capability(Product.class, "Product.Publish");
        }
    }
    static final class MemberNarrowingModel extends FoundgineModel {
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(ProductModel.class);
            FoundgineAuthorization.authorization(model, Actor.class).role("writeOnly")
                    .read(Product.class).update(Product.class)
                    .fieldWrite(Product.class, Product::name);
            FoundgineAuthorization.authorization(model, Actor.class).role("readOnly")
                    .read(Product.class).update(Product.class)
                    .fieldRead(Product.class, Product::name);
        }
    }
    static final class ReadOnlyExportModel extends FoundgineModel {
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(CustomerModel.class);
            FoundgineAuthorization.authorization(model, Actor.class).role("reader").read(Customer.class);
        }
    }

    static final class ShopModel extends FoundgineModel {
        @Override public void configure(FoundgineModelRegistrar model) {
            model.configure(CustomerModel.class).configure(OrderModel.class);
            FoundgineAuthorization.authorization(model, Actor.class)
                    .claim(Actor::customerId, "customer_id")
                    .role("customer")
                        .readWhere(Customer.class, Actor::customerId, Customer::id)
                        .capability(Customer.class, "Customer.Export")
                        .readWhere(Order.class, Actor::customerId, Order::customerId);
            FoundgineAuthorization.authorization(model, Actor.class).role("manager")
                    .read(Customer.class).read(Order.class);
        }
    }

    private static AuthorizationIdentity customer(String customerId, String... roles) {
        return new AuthorizationIdentity(true, Set.of(roles), Map.of("customer_id", customerId));
    }

    @Test
    void fluent_declaration_derives_root_roles_and_projects_typed_claims() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ShopModel());
        assertEquals(Set.of("customer", "manager"), Set.copyOf(authorization.rootRoles("Customer")));
        assertEquals(Set.of("customer", "manager"), Set.copyOf(authorization.rootRoles("Order")));
        assertEquals(42, authorization.createExecutionContext(customer("42", "customer")).effectiveValues().get("user.CustomerId"));
        assertNull(authorization.missingClaimError(customer("42", "customer")));
    }

    @Test
    void conditional_policy_uses_the_validated_actor_claim() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ShopModel());
        ISemanticAuthorizationPolicy policy = authorization.createPolicy(() -> customer("42", "customer"));
        assertTrue(policy.canAccessEntity(EntityId.create("Customer")));
        assertEquals(AuthorizationPredicateKind.EQUAL,
                policy.getPredicate(EntityId.create("Customer"), AuthorizationOperation.READ).kind());
        assertFalse(policy.canWriteEntity(EntityId.create("Customer")));
    }

    @Test
    void fluent_write_field_relationship_and_capability_grants_reach_runtime_policy() {
        var authorization = FoundgineAuthorization.buildAuthorization(new WriterModel());
        var identity = new AuthorizationIdentity(true, Set.of("writer"), Map.of());
        var policy = authorization.createPolicy(() -> identity);
        var product = EntityId.create("Product");
        assertTrue(policy.canWriteEntity(product));
        assertTrue(policy.canWriteField(product, com.foundgine.core.abstractions.FieldId.create("Product", "Name")));
        assertTrue(policy.canWriteRelationship(product, com.foundgine.core.abstractions.RelationshipId.create("Product", "Category")));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.ALLOWED,
                policy.getEntityAccess(product, AuthorizationOperation.WRITE,
                        new com.foundgine.core.abstractions.AuthorizationOperationName("Product.Publish")));
    }

    @Test
    void named_capability_preserves_the_entity_row_predicate() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ShopModel());
        ISemanticAuthorizationPolicy policy = authorization.createPolicy(() -> customer("42", "customer"));
        var decision = policy.getEntityAccess(EntityId.create("Customer"), AuthorizationOperation.READ,
                new com.foundgine.core.abstractions.AuthorizationOperationName("Customer.Export"));
        assertEquals(AuthorizationAccess.CONDITIONAL, decision.access());
        assertEquals(AuthorizationPredicateKind.EQUAL, decision.predicate().kind());
    }

    @Test
    void read_permission_does_not_grant_the_export_capability() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ReadOnlyExportModel());
        ISemanticAuthorizationPolicy policy = authorization.createPolicy(() -> customer("42", "reader"));
        assertTrue(policy.canAccessEntity(EntityId.create("Customer")));
        var export = policy.getEntityAccess(EntityId.create("Customer"), AuthorizationOperation.READ,
                new com.foundgine.core.abstractions.AuthorizationOperationName("Customer.Export"));
        assertEquals(AuthorizationAccess.DENIED, export.access());
    }

    @Test
    void malformed_claim_is_reported_and_fails_closed() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ShopModel());
        var identity = customer("not-an-int", "customer");
        var policy = authorization.createPolicy(() -> identity);
        assertNotNull(authorization.missingClaimError(identity));
        assertEquals(AuthorizationPredicateKind.CONSTANT,
                policy.getPredicate(EntityId.create("Customer"), AuthorizationOperation.READ).kind());
    }

    @Test
    void unrestricted_role_does_not_erase_another_roles_row_predicate() {
        var authorization = FoundgineAuthorization.buildAuthorization(new ShopModel());
        var identity = customer("42", "customer", "manager");
        var policy = authorization.createPolicy(() -> identity);
        assertEquals(AuthorizationPredicateKind.EQUAL,
                policy.getPredicate(EntityId.create("Customer"), AuthorizationOperation.READ).kind());
    }

    @Test
    void member_grants_narrow_only_their_own_operation_family() {
        var authorization = FoundgineAuthorization.buildAuthorization(new MemberNarrowingModel());
        var entity = EntityId.create("Product");
        var name = com.foundgine.core.abstractions.FieldId.create("Product", "Name");
        var other = com.foundgine.core.abstractions.FieldId.create("Product", "Category");
        var writer = authorization.createPolicy(() -> new AuthorizationIdentity(true, Set.of("writeOnly"), Map.of()));
        assertTrue(writer.canAccessField(entity, name));
        assertTrue(writer.canAccessField(entity, other));
        assertTrue(writer.canWriteField(entity, name));
        assertFalse(writer.canWriteField(entity, other));
        var reader = authorization.createPolicy(() -> new AuthorizationIdentity(true, Set.of("readOnly"), Map.of()));
        assertTrue(reader.canAccessField(entity, name));
        assertFalse(reader.canAccessField(entity, other));
        assertTrue(reader.canWriteField(entity, other));
    }
}
