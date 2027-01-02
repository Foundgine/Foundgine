package com.foundgine.samples.supplychain.advanced.yaml.authorization;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.semantic.configuration.FieldNaming;
import com.foundgine.runtime.authorization.FoundgineAuthorizationBuilder;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelBuilder;
import com.foundgine.core.semantic.configuration.FoundgineModelConfiguration;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;

/**
 * Authorization-only semantic model for the two command entities consumed by the mutation pipeline.
 * They deliberately live outside the persisted SupplyChain model: command payloads are not database entities.
 */
public final class CommandAuthorizationModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.configure(PlaceOrderCommandSemantics.class);
        model.configure(CancelOrderCommandSemantics.class);

        FoundgineAuthorizationBuilder<CommandActor> authorization = FoundgineAuthorization.authorization(model, CommandActor.class);
        authorization.role("CUSTOMER")
                .readNested(PlaceOrderCommand.class)
                .create(PlaceOrderCommand.class)
                .fieldRead(PlaceOrderCommand.class, PlaceOrderCommand::orderId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::actor)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::customerId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::productId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::quantity)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::idempotencyKey)
                .readNested(CancelOrderCommand.class)
                .create(CancelOrderCommand.class)
                .fieldRead(CancelOrderCommand.class, CancelOrderCommand::orderId)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::actor)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::orderId)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::idempotencyKey);
        authorization.role("SUPPLY_CHAIN_MANAGER")
                .readNested(PlaceOrderCommand.class)
                .create(PlaceOrderCommand.class)
                .fieldRead(PlaceOrderCommand.class, PlaceOrderCommand::orderId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::actor)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::customerId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::productId)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::quantity)
                .fieldWrite(PlaceOrderCommand.class, PlaceOrderCommand::idempotencyKey)
                .readNested(CancelOrderCommand.class)
                .create(CancelOrderCommand.class)
                .fieldRead(CancelOrderCommand.class, CancelOrderCommand::orderId)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::actor)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::orderId)
                .fieldWrite(CancelOrderCommand.class, CancelOrderCommand::idempotencyKey);
    }

    public record PlaceOrderCommand(String actor, int customerId, int productId, int quantity,
            String idempotencyKey, Integer orderId) {}
    public record CancelOrderCommand(String actor, int orderId, String idempotencyKey) {}
    public record CommandActor(String tenantId) {}

    public static final class PlaceOrderCommandSemantics extends FoundgineModelConfiguration<PlaceOrderCommand> {
        @Override public void configure(FoundgineModelBuilder<PlaceOrderCommand> model) {
            model.toEntity("PlaceOrderCommand").hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    public static final class CancelOrderCommandSemantics extends FoundgineModelConfiguration<CancelOrderCommand> {
        @Override public void configure(FoundgineModelBuilder<CancelOrderCommand> model) {
            model.toEntity("CancelOrderCommand").hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }
}
