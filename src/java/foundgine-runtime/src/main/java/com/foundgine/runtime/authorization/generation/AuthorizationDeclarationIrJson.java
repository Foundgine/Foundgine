package com.foundgine.runtime.authorization.generation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Strict reader for the versioned JSON emitted by the Foundgine authorization front ends. */
public final class AuthorizationDeclarationIrJson {
    private static final ObjectMapper JSON = new ObjectMapper();
    private AuthorizationDeclarationIrJson() {}

    public static AuthorizationDeclarationIr deserialize(String json) {
        try {
            JsonNode root = JSON.readTree(json);
            List<AuthorizationDeclarationIr.Claim> claims = new ArrayList<>();
            root.path("claims").forEach(x -> claims.add(new AuthorizationDeclarationIr.Claim(
                    text(x, "member"), text(x, "claimName"), scalar(text(x, "scalarType")))));
            List<AuthorizationDeclarationIr.Entity> entities = new ArrayList<>();
            root.path("entities").forEach(x -> entities.add(new AuthorizationDeclarationIr.Entity(
                    text(x, "semanticId"), text(x, "sourceType"))));
            List<AuthorizationDeclarationIr.Role> roles = new ArrayList<>();
            root.path("roles").forEach(role -> {
                List<AuthorizationDeclarationIr.Grant> grants = new ArrayList<>();
                role.path("grants").forEach(grant -> {
                    List<AuthorizationDeclarationIr.Operation> operations = new ArrayList<>();
                    grant.path("operations").forEach(x -> operations.add(operation(x.asText())));
                    List<AuthorizationDeclarationIr.MemberGrant> fields = members(grant.path("fields"));
                    List<AuthorizationDeclarationIr.MemberGrant> relationships = members(grant.path("relationships"));
                    List<String> capabilities = new ArrayList<>();
                    grant.path("capabilities").forEach(x -> capabilities.add(x.asText()));
                    grants.add(new AuthorizationDeclarationIr.Grant(text(grant, "entityId"), operations,
                            scope(text(grant, "scope")), grant.has("predicate") ? predicate(grant.path("predicate")) : null,
                            fields, relationships, capabilities, conditions(grant.path("capabilityConditions")),
                            fieldSelection(grant)));
                });
                roles.add(new AuthorizationDeclarationIr.Role(text(role, "name"), grants));
            });
            List<AuthorizationDeclarationIr.Overlay> overlays = new ArrayList<>();
            root.path("overlays").forEach(x -> overlays.add(new AuthorizationDeclarationIr.Overlay(
                    AuthorizationDeclarationIr.OverlayOperation.valueOf(text(x, "operation").toUpperCase(Locale.ROOT)),
                    text(x, "target"), text(x, "source"))));
            return new AuthorizationDeclarationIr(root.path("schemaVersion").asInt(), text(root, "actorType"),
                    claims, entities, roles, overlays).normalize();
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid Foundgine authorization declaration JSON.", invalid);
        }
    }

    /**
     * Reads {@code fieldSelection}: {@code {"mode":"includeAll"|"excludeAll","except":[...]}}. A selection that cannot be
     * read exactly is an error, never a dropped restriction: ignoring one would widen the grant.
     */
    private static AuthorizationDeclarationIr.FieldSelection fieldSelection(JsonNode grant) {
        JsonNode selection = grant.get("fieldSelection");
        if (selection == null) return null;
        if (selection.isNull() || !selection.isObject()) throw new IllegalArgumentException("fieldSelection must be an object.");
        AuthorizationDeclarationIr.FieldMode mode = switch (text(selection, "mode")) {
            case "includeAll" -> AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL;
            case "excludeAll" -> AuthorizationDeclarationIr.FieldMode.EXCLUDE_ALL;
            default -> throw new IllegalArgumentException("Unsupported authorization field mode: " + text(selection, "mode"));
        };
        JsonNode except = selection.get("except");
        if (except == null || !except.isArray()) throw new IllegalArgumentException("fieldSelection.except must be an array.");
        List<String> members = new ArrayList<>();
        except.forEach(x -> {
            if (!x.isTextual()) throw new IllegalArgumentException("fieldSelection.except must contain strings.");
            members.add(x.asText());
        });
        return new AuthorizationDeclarationIr.FieldSelection(mode, members);
    }

    private static List<AuthorizationDeclarationIr.CapabilityCondition> conditions(JsonNode values) {
        List<AuthorizationDeclarationIr.CapabilityCondition> result = new ArrayList<>();
        values.forEach(x -> {
            List<AuthorizationDeclarationIr.Evidence> evidence = new ArrayList<>();
            x.path("evidence").forEach(e -> evidence.add(new AuthorizationDeclarationIr.Evidence(text(e, "claim"),
                    e.has("value") && !e.get("value").isNull() ? text(e, "value") : null,
                    e.has("pattern") && !e.get("pattern").isNull() ? text(e, "pattern") : null,
                    optionalLength(e, "minLength"), optionalLength(e, "maxLength"))));
            JsonNode age = x.get("maxAgeSeconds");
            if (age != null && !age.isNull() && !age.isIntegralNumber()) throw new IllegalArgumentException("maxAgeSeconds must be an integer.");
            JsonNode claim = x.get("authTimeClaim");
            if (claim != null && !claim.isNull() && !claim.isTextual()) throw new IllegalArgumentException("authTimeClaim must be a string.");
            result.add(new AuthorizationDeclarationIr.CapabilityCondition(text(x, "capability"),
                    x.has("predicate") ? predicate(x.path("predicate")) : null,
                    age == null || age.isNull() ? null : age.asLong(),
                    claim == null || claim.isNull() ? null : claim.asText(), evidence));
        });
        return result;
    }

    private static List<AuthorizationDeclarationIr.MemberGrant> members(JsonNode values) {
        List<AuthorizationDeclarationIr.MemberGrant> result = new ArrayList<>();
        values.forEach(x -> {
            List<AuthorizationDeclarationIr.Operation> operations = new ArrayList<>();
            x.path("operations").forEach(op -> operations.add(operation(op.asText())));
            result.add(new AuthorizationDeclarationIr.MemberGrant(text(x, "member"), operations));
        });
        return result;
    }

    private static AuthorizationDeclarationIr.Predicate predicate(JsonNode node) {
        return switch (text(node, "kind")) {
            case "constant" -> new AuthorizationDeclarationIr.Constant(node.path("value").asBoolean());
            case "actor" -> new AuthorizationDeclarationIr.Actor(text(node, "name"));
            case "resource" -> new AuthorizationDeclarationIr.Resource(text(node, "name"));
            case "equal" -> new AuthorizationDeclarationIr.Equal(predicate(node.path("left")), predicate(node.path("right")));
            case "notEqual", "not-equal" -> new AuthorizationDeclarationIr.NotEqual(predicate(node.path("left")), predicate(node.path("right")));
            case "and" -> new AuthorizationDeclarationIr.And(predicate(node.path("left")), predicate(node.path("right")));
            case "or" -> new AuthorizationDeclarationIr.Or(predicate(node.path("left")), predicate(node.path("right")));
            case "not" -> new AuthorizationDeclarationIr.Not(predicate(node.path("operand")));
            default -> throw new IllegalArgumentException("Unsupported authorization predicate kind: " + text(node, "kind"));
        };
    }

    /** Reads an optional whole-number length without coercing decimals or out-of-range values. */
    private static Integer optionalLength(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException(field + " must be an integer.");
        return value.intValue();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) throw new IllegalArgumentException("Missing string field: " + field);
        return value.asText();
    }
    private static AuthorizationDeclarationIr.ScalarType scalar(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "string" -> AuthorizationDeclarationIr.ScalarType.STRING;
            case "int32" -> AuthorizationDeclarationIr.ScalarType.INT32;
            case "int64" -> AuthorizationDeclarationIr.ScalarType.INT64;
            case "uuid" -> AuthorizationDeclarationIr.ScalarType.UUID;
            default -> throw new IllegalArgumentException("Unsupported authorization scalar: " + value);
        };
    }
    private static AuthorizationDeclarationIr.Operation operation(String value) {
        return AuthorizationDeclarationIr.Operation.valueOf(value.toUpperCase(Locale.ROOT));
    }
    private static AuthorizationDeclarationIr.Scope scope(String value) {
        return AuthorizationDeclarationIr.Scope.valueOf(value.toUpperCase(Locale.ROOT));
    }
}
