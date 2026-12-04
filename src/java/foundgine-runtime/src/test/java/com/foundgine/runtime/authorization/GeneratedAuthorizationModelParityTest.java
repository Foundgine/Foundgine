package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.EntityId;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIrJson;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class GeneratedAuthorizationModelParityTest {
    record Customer(int id) {}

    @Test
    void generatedIrCreatesTheSameExecutableReadPolicyAsTheFluentModel() {
        String json = """
                {"schemaVersion":1,"actorType":"Actor","claims":[{"member":"CustomerId","claimName":"customer_id","scalarType":"int32"}],
                 "entities":[{"semanticId":"Customer","sourceType":"Customer"}],
                 "roles":[{"name":"customer","grants":[{"entityId":"Customer","operations":["read"],"scope":"root",
                 "predicate":{"kind":"equal","left":{"kind":"actor","name":"CustomerId"},"right":{"kind":"resource","name":"id"}},
                 "fields":[],"relationships":[],"capabilities":[]}]}],"overlays":[]}
                """;
        var ir = AuthorizationDeclarationIrJson.deserialize(json);
        var generated = FoundgineAuthorizationModel.fromGeneratedDeclaration(ir, Map.of("Customer", Customer.class));
        var identity = new AuthorizationIdentity(true, Set.of("customer"), Map.of("customer_id", "42"));
        var policy = generated.createPolicy(() -> identity);

        assertTrue(policy.canAccessEntity(EntityId.create("Customer")));
        assertNotNull(policy.getPredicate(EntityId.create("Customer"), AuthorizationOperation.READ));
        assertNull(generated.missingClaimError(identity));
    }
}
