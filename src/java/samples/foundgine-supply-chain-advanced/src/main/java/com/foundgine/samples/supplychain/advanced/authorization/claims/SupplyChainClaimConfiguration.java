package com.foundgine.samples.supplychain.advanced.authorization.claims;

import com.foundgine.runtime.authorization.ClientClaimsValidator;

import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/** Supply Chain client-claim declarations paired with the fluent authorization model. */
public final class SupplyChainClaimConfiguration {
    private SupplyChainClaimConfiguration() {}

    public static ClientClaimsValidator.Schema build(FoundgineAuthorizationModel authorization) {
        Objects.requireNonNull(authorization, "authorization");
        Map<String, ClientClaimsValidator.Validator> validators = new HashMap<>();
        validators.put("scope", validator("scope", raw ->
                raw.equals("read-only") || raw.equals("full")
                        ? new ClientClaimsValidator.Parsed(true, null, raw)
                        : new ClientClaimsValidator.Parsed(false, "Must be 'read-only' or 'full'.", null)));
        validators.put("warehouse", validator("warehouse", raw -> {
            var check = authorization.validateClaim("warehouse", raw);
            return check == null
                    ? new ClientClaimsValidator.Parsed(false, "Claim is not declared by the authorization model.", null)
                    : new ClientClaimsValidator.Parsed(check.valid(), check.reason(), check.value());
        }));
        validators.put("reason", modelValidator(authorization, "reason"));
        validators.put("change_ticket", modelValidator(authorization, "change_ticket"));
        validators.put("max_rows", validator("max_rows", raw -> {
            try {
                if (!raw.matches("[0-9]+")) throw new NumberFormatException();
                int value = Integer.parseInt(raw);
                return value > 0 && value <= 10_000
                        ? new ClientClaimsValidator.Parsed(true, null, value)
                        : new ClientClaimsValidator.Parsed(false, "Must be a positive integer no greater than 10,000.", 0);
            } catch (NumberFormatException e) {
                return new ClientClaimsValidator.Parsed(false, "Must be a positive integer no greater than 10,000.", 0);
            }
        }));
        validators.put("not_after", validator("not_after", raw -> {
            try {
                return new ClientClaimsValidator.Parsed(true, null, OffsetDateTime.parse(raw));
            } catch (Exception e) {
                try {
                    return new ClientClaimsValidator.Parsed(true, null, Instant.parse(raw));
                } catch (Exception ignored) {
                    return new ClientClaimsValidator.Parsed(false, "Must be a valid ISO-8601 timestamp.", null);
                }
            }
        }));

        var reserved = new HashSet<>(Set.of(
                "tenant_id", "role", "tenant", "tenantid", "actor", "isadmin", "admin",
                "permissions", "capabilities", "scopes"));
        var hostile = Set.of("isadmin", "admin", "permissions", "capabilities", "scopes");
        return new ClientClaimsValidator.Schema("SupplyChain", reserved, hostile, validators,
                "not_after", Duration.ofDays(7), new HashSet<>(authorization.evidenceClaims()));
    }

    private static ClientClaimsValidator.Validator modelValidator(FoundgineAuthorizationModel authorization, String key) {
        return validator(key, raw -> {
            var check = authorization.validateClaim(key, raw);
            return check == null
                    ? new ClientClaimsValidator.Parsed(false, "Claim is not declared by the authorization model.", null)
                    : new ClientClaimsValidator.Parsed(check.valid(), check.reason(), check.value());
        });
    }

    private static ClientClaimsValidator.Validator validator(String key, java.util.function.Function<String, ClientClaimsValidator.Parsed> parser) {
        return new ClientClaimsValidator.Validator() {
            @Override public String key() { return key; }
            @Override public ClientClaimsValidator.Parsed parse(String raw) { return parser.apply(raw); }
        };
    }
}
