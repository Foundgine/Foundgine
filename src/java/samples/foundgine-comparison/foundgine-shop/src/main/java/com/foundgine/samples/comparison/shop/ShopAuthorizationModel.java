package com.foundgine.samples.comparison.shop;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.comparison.shop.Domain.*;

/** Compile-time input for the generated Shop authorization declaration. */
public final class ShopAuthorizationModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        FoundgineAuthorization.authorization(model, ShopActor.class)
                .claim(ShopActor::customerId, "customer_id")
                .role("customer")
                    .readWhere(Customer.class, ShopActor::customerId, Customer::id)
                    .readWhere(Order.class, ShopActor::customerId, Order::customerId)
                    .readNested(OrderLine.class)
                    .read(Product.class);
        FoundgineAuthorization.authorization(model, ShopActor.class)
                .role("manager")
                    .read(Customer.class)
                    .read(Order.class)
                    .read(OrderLine.class)
                    .read(Product.class);
    }

    public record ShopActor(int customerId) {}
}
