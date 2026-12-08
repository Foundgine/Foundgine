package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * YAML v1 front-end compiler. It produces a normalized, provider-neutral configuration document;
 * host activation and provider registration remain separate operations.
 */
public final class FoundgineYamlConfigurationCompiler {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory()).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final ObjectMapper JSON = new ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    private static final Set<String> SECRET_PROPERTY_NAMES = Set.of(
            "password", "clientSecret", "accessToken", "refreshToken", "privateKey", "secret", "token");

    private FoundgineYamlConfigurationCompiler() {}

    public static FoundgineYamlCompilation compile(String yaml) {
        return compileDocument(parse(yaml));
    }

    /**
     * Compiles a root file and the files named by its {@code include} list.
     * {@code source} receives a '/'-separated path relative to the root file's folder and returns
     * the file's text, or null when it does not exist.
     */
    public static FoundgineYamlCompilation compile(String rootPath, Function<String, String> source) {
        return compileDocument(FoundgineYamlIncludeResolver.resolve(rootPath, source));
    }

    /** Compiles a YAML file from disk. Included files must stay inside the root file's folder. */
    public static FoundgineYamlCompilation compileFile(Path rootFile) {
        Objects.requireNonNull(rootFile, "rootFile");
        Path root = rootFile.toAbsolutePath().normalize();
        Path folder = root.getParent();
        return compile(root.getFileName().toString(), relative -> {
            Path file = folder.resolve(relative).normalize();
            if (!Files.isRegularFile(file)) return null;
            try {
                if (!file.toRealPath().startsWith(folder.toRealPath()))
                    throw new FoundgineYamlConfigurationException(List.of(
                            "Included file '" + relative + "' resolves outside the configuration folder."));
                return Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        });
    }

    /** Compiles a classpath resource such as {@code /foundgine/supply-chain.yaml} and its includes. */
    public static FoundgineYamlCompilation compileResource(Class<?> anchor, String resource) {
        Objects.requireNonNull(anchor, "anchor");
        if (resource == null || !resource.startsWith("/"))
            throw new IllegalArgumentException("resource must be an absolute classpath path");
        int slash = resource.lastIndexOf('/');
        String folder = resource.substring(0, slash + 1);
        return compile(resource.substring(slash + 1), relative -> {
            try (InputStream input = anchor.getResourceAsStream(folder + relative)) {
                return input == null ? null : new String(input.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        });
    }

    static JsonNode parse(String yaml) {
        if (yaml == null || yaml.isBlank()) throw new IllegalArgumentException("yaml must not be blank");
        final JsonNode document;
        try (JsonParser parser = YAML.createParser(yaml)) {
            document = YAML.readTree(parser);
            if (parser.nextToken() != null)
                throw new FoundgineYamlConfigurationException(List.of("Exactly one YAML document is required."));
        } catch (JsonProcessingException exception) {
            throw new FoundgineYamlConfigurationException(List.of("YAML parse error: " + exception.getOriginalMessage()));
        } catch (java.io.IOException exception) {
            throw new FoundgineYamlConfigurationException(List.of("YAML input error: " + exception.getMessage()));
        }
        if (document == null || !document.isObject())
            throw new FoundgineYamlConfigurationException(List.of("The YAML document root must be a mapping."));
        return document;
    }

    private static FoundgineYamlCompilation compileDocument(JsonNode document) {
        List<String> errors = validate(document);
        if (!errors.isEmpty()) throw new FoundgineYamlConfigurationException(errors);
        JsonNode normalized = normalize(document);
        JsonNode canonicalNode = sort(normalized);
        final String canonical;
        try {
            canonical = JSON.writeValueAsString(canonicalNode);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to canonicalize validated configuration.", exception);
        }
        return new FoundgineYamlCompilation(normalized, canonical, sha256(canonical));
    }

    /** Builds a host activation plan after selecting exactly one version of each logical model. */
    public static FoundgineYamlActivationPlan createActivationPlan(
            FoundgineYamlCompilation compilation, java.util.Map<String, String> selectedVersions) {
        java.util.Objects.requireNonNull(compilation, "compilation");
        JsonNode root = compilation.document();
        JsonNode models = root.path("models");
        java.util.Map<String, java.util.List<JsonNode>> groups = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (JsonNode model : models) groups.computeIfAbsent(text(model, "name"), ignored -> new java.util.ArrayList<>()).add(model);
        List<FoundgineYamlActivationPlan.ModelBinding> selected = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            String requested = null;
            if (selectedVersions != null) {
                for (var selection : selectedVersions.entrySet())
                    if (selection.getKey().equalsIgnoreCase(entry.getKey())) requested = selection.getValue();
            }
            List<JsonNode> versions = entry.getValue();
            JsonNode chosen;
            if (requested == null) {
                if (versions.size() != 1) throw new FoundgineYamlConfigurationException(List.of(
                        "Model '" + entry.getKey() + "' has " + versions.size() + " versions; select one explicitly."));
                chosen = versions.get(0);
            } else {
                final String requestedVersion = requested;
                chosen = versions.stream().filter(x -> requestedVersion.equalsIgnoreCase(text(x, "version"))).findFirst()
                        .orElseThrow(() -> new FoundgineYamlConfigurationException(List.of(
                                "Model '" + entry.getKey() + "' has no version '" + requestedVersion + "'.")));
            }
            JsonNode integration = chosen.path("integration");
            JsonNode db = integration.path("db");
            JsonNode api = integration.path("api");
            FoundgineYamlActivationPlan.DatabaseBinding database = db.isObject() ? new FoundgineYamlActivationPlan.DatabaseBinding(
                    text(db, "connectionRef"), nullableText(db, "schema"), text(db, "table"),
                    stringList(db.path("key")), stringMap(db.path("propertyMappings"))) : null;
            FoundgineYamlActivationPlan.ApiBinding apiBinding = api.isObject() ? new FoundgineYamlActivationPlan.ApiBinding(
                    text(api, "domainRef"), stringList(api.path("endpointRefs")), nullableText(api, "authenticationRef")) : null;
            selected.add(new FoundgineYamlActivationPlan.ModelBinding(text(chosen, "name"), text(chosen, "version"),
                    text(chosen, "classification"), database, apiBinding));
        }
        if (selectedVersions != null) for (String requestedName : selectedVersions.keySet())
            if (groups.keySet().stream().noneMatch(name -> name.equalsIgnoreCase(requestedName)))
                throw new FoundgineYamlConfigurationException(List.of(
                        "Selected version references unknown model '" + requestedName + "'."));
        List<FoundgineYamlActivationPlan.ServiceRequirement> services = new ArrayList<>();
        for (JsonNode item : root.path("services")) services.add(new FoundgineYamlActivationPlan.ServiceRequirement(
                text(item, "id"), text(item, "kind"), text(item, "contract"), text(item, "contractVersion")));
        List<FoundgineYamlActivationPlan.AuthenticationRequirement> authentication = new ArrayList<>();
        for (JsonNode item : root.path("authentication")) authentication.add(new FoundgineYamlActivationPlan.AuthenticationRequirement(
                text(item, "id"), text(item, "type"), text(item, "credentialRef")));
        List<FoundgineYamlActivationPlan.EndpointRequirement> endpoints = new ArrayList<>();
        for (JsonNode domain : root.path("extensions").path("foundgine.http").path("domains"))
            for (JsonNode endpoint : domain.path("endpoints")) endpoints.add(new FoundgineYamlActivationPlan.EndpointRequirement(
                    text(domain, "id"), text(endpoint, "id"), text(endpoint, "method"), text(endpoint, "path")));
        selected.sort(java.util.Comparator.comparing(FoundgineYamlActivationPlan.ModelBinding::name));
        List<FoundgineYamlActivationPlan.HookRequirement> hooks = new ArrayList<>();
        for (JsonNode model : root.path("models")) {
            String modelName = text(model, "name"), modelVersion = text(model, "version");
            if (selected.stream().noneMatch(m -> m.name().equals(modelName) && m.version().equals(modelVersion))) continue;
            for (JsonNode hook : model.path("hooks")) hooks.add(new FoundgineYamlActivationPlan.HookRequirement(
                    modelName, modelVersion, text(hook, "id"), text(hook, "type"), nullableText(hook, "serviceRef"),
                    nullableText(hook, "endpointRef"), nullableText(hook, "workflowRef")));
        }
        return new FoundgineYamlActivationPlan(text(root.path("domain"), "name"), text(root.path("domain"), "version"),
                compilation.fingerprint(), selected, services, authentication, endpoints, hooks);
    }

    private static String nullableText(JsonNode node, String field) { return text(node, field); }
    private static List<String> stringList(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node.isArray()) for (JsonNode value : node) if (value.isTextual()) result.add(value.asText());
        return List.copyOf(result);
    }
    private static java.util.Map<String, String> stringMap(JsonNode node) {
        java.util.Map<String, String> result = new java.util.TreeMap<>();
        if (node.isObject()) node.fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
        return java.util.Map.copyOf(result);
    }

    private static List<String> validate(JsonNode root) {
        List<String> errors = new ArrayList<>();
        validateUnknownFields(root, errors);
        validateRequiredStructure(root, errors);
        if (!root.path("schemaVersion").isInt() || root.path("schemaVersion").intValue() != 1)
            errors.add("schemaVersion must be 1.");
        JsonNode domain = root.path("domain");
        if (!domain.isObject()) errors.add("domain is required and must be an object.");
        else {
            requireString(domain, "name", "domain", errors);
            requireString(domain, "namespace", "domain", errors);
            requireString(domain, "version", "domain", errors);
        }

        JsonNode models = root.path("models");
        if (!models.isArray() || models.isEmpty()) errors.add("models must contain at least one model.");
        Set<String> services = index(root.path("services"), "service", errors);
        Set<String> authentication = index(root.path("authentication"), "authentication", errors);
        Set<String> workflows = index(root.path("workflows"), "workflow", errors);
        Set<String> endpoints = new HashSet<>();
        Set<String> httpDomainIds = new HashSet<>();
        java.util.Map<String, String> endpointDomains = new java.util.HashMap<>();
        JsonNode httpDomains = root.path("extensions").path("foundgine.http").path("domains");
        if (httpDomains.isArray()) {
            for (JsonNode apiDomain : httpDomains) {
                String apiDomainId = text(apiDomain, "id");
                if (apiDomainId != null && !httpDomainIds.add(apiDomainId)) errors.add("Duplicate HTTP domain id '" + apiDomainId + "'.");
                requireString(apiDomain, "baseUrlRef", "HTTP domain '" + apiDomainId + "'.", errors);
                String domainAuth = text(apiDomain, "authenticationRef");
                if (domainAuth != null && !authentication.contains(domainAuth))
                    errors.add("HTTP domain '" + text(apiDomain, "id") + "' references unknown authentication '" + domainAuth + "'.");
                JsonNode endpointList = apiDomain.path("endpoints");
                if (!endpointList.isArray()) continue;
                for (JsonNode endpoint : endpointList) {
                    String id = text(endpoint, "id");
                    if (id != null) {
                        if (!endpoints.add(id)) errors.add("Duplicate HTTP endpoint id '" + id + "'.");
                        else if (apiDomainId != null) endpointDomains.put(id, apiDomainId);
                        String method = text(endpoint, "method");
                        if (method == null || !Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method))
                            errors.add("HTTP endpoint '" + id + "' has unsupported method '" + method + "'.");
                        String path = text(endpoint, "path");
                        if (path == null || !path.startsWith("/") || path.startsWith("//"))
                            errors.add("HTTP endpoint '" + id + "' path must be a relative path beginning with one '/'.");
                        validateStringMap(endpoint.path("query"), "HTTP endpoint '" + id + ".query", errors);
                        validateStringMap(endpoint.path("headers"), "HTTP endpoint '" + id + ".headers", errors);
                    }
                }
            }
        }

        Set<String> identities = new HashSet<>();
        Set<String> modelNames = new HashSet<>();
        if (models.isArray()) {
            for (JsonNode model : models) {
                String name = text(model, "name");
                String version = text(model, "version");
                String classification = text(model, "classification");
                if (name == null) { errors.add("Each model requires a name."); continue; }
                if (version == null) errors.add("Model '" + name + "' requires a version.");
                if (!"db".equals(classification) && !"api".equals(classification))
                    errors.add("Model '" + name + "' must declare classification 'db' or 'api'.");
                String identity = name + "@" + version;
                if (!identities.add(identity)) errors.add("Duplicate model identity '" + identity + "'.");
                modelNames.add(name);

                JsonNode integration = model.path("integration");
                boolean hasDb = integration.path("db").isObject();
                boolean hasApi = integration.path("api").isObject();
                if (hasDb == hasApi || ("db".equals(classification) && !hasDb) || ("api".equals(classification) && !hasApi))
                    errors.add("Model '" + name + "' must declare exactly one source binding matching classification '" + classification + "'.");

                Set<String> properties = new HashSet<>();
                JsonNode propertyList = model.path("properties");
                if (propertyList.isArray()) for (JsonNode property : propertyList) {
                    String propertyName = text(property, "name");
                    if (propertyName == null) errors.add("Model '" + name + "' contains a property without a name.");
                    else if (!properties.add(propertyName)) errors.add("Model '" + name + "' contains duplicate property '" + propertyName + "'.");
                }

                if (hasDb) {
                    JsonNode db = integration.path("db");
                    requireString(db, "connectionRef", "model '" + name + "'.integration.db", errors);
                    requireString(db, "table", "model '" + name + "'.integration.db", errors);
                }
                if (hasApi) {
                    JsonNode api = integration.path("api");
                    requireString(api, "domainRef", "model '" + name + "'.integration.api", errors);
                    String apiDomainRef = text(api, "domainRef");
                    if (apiDomainRef != null && !httpDomainIds.contains(apiDomainRef))
                        errors.add("Model '" + name + "' references unknown HTTP domain '" + apiDomainRef + "'.");
                    JsonNode refs = api.path("endpointRefs");
                    if (!refs.isArray() || refs.isEmpty()) errors.add("Model '" + name + "' API source requires endpointRefs.");
                    else for (JsonNode ref : refs) if (ref.isTextual()) {
                        if (!endpoints.contains(ref.asText())) errors.add("Model '" + name + "' references unknown HTTP endpoint '" + ref.asText() + "'.");
                        else if (apiDomainRef != null && endpointDomains.containsKey(ref.asText()) && !apiDomainRef.equals(endpointDomains.get(ref.asText())))
                            errors.add("Model '" + name + "' endpoint '" + ref.asText() + "' belongs to HTTP domain '" + endpointDomains.get(ref.asText()) + "', not '" + apiDomainRef + "'.");
                    }
                    String authRef = text(api, "authenticationRef");
                    if (authRef != null && !authentication.contains(authRef))
                        errors.add("Model '" + name + "' references unknown authentication '" + authRef + "'.");
                }

                JsonNode hooks = model.path("hooks");
                Set<String> modelHookIds = new HashSet<>();
                if (hooks.isArray()) for (JsonNode hook : hooks) {
                    String hookId = text(hook, "id");
                    if (hookId != null) modelHookIds.add(hookId);
                }
                JsonNode operations = model.path("operations");
                if (operations.isArray()) for (JsonNode operation : operations) {
                    String endpointRef = text(operation, "endpointRef");
                    if (endpointRef != null && !endpoints.contains(endpointRef))
                        errors.add("Operation '" + text(operation, "id") + "' references unknown endpoint '" + endpointRef + "'.");
                    else if (endpointRef != null && hasApi && text(integration.path("api"), "domainRef") != null
                            && endpointDomains.containsKey(endpointRef)
                            && !text(integration.path("api"), "domainRef").equals(endpointDomains.get(endpointRef)))
                        errors.add("Operation '" + text(operation, "id") + "' endpoint '" + endpointRef
                                + "' belongs to HTTP domain '" + endpointDomains.get(endpointRef) + "', not '"
                                + text(integration.path("api"), "domainRef") + "'.");
                    JsonNode hookRefs = operation.path("hookRefs");
                    if (hookRefs.isArray()) for (JsonNode hookRef : hookRefs)
                        if (hookRef.isTextual() && !modelHookIds.contains(hookRef.asText()))
                            errors.add("Operation '" + text(operation, "id") + "' references unknown hook '" + hookRef.asText() + "'.");
                }

                if (hooks.isArray()) for (JsonNode hook : hooks) {
                    String type = text(hook, "type");
                    String serviceRef = text(hook, "serviceRef");
                    String endpointRef = text(hook, "endpointRef");
                    if ("custom".equals(type) && (serviceRef == null || !services.contains(serviceRef)))
                        errors.add("Custom hook '" + text(hook, "id") + "' must reference a registered service.");
                    if ("api".equals(type) && (endpointRef == null || !endpoints.contains(endpointRef)))
                        errors.add("API hook '" + text(hook, "id") + "' must reference a declared endpoint.");
                    String workflowRef = text(hook, "workflowRef");
                    if ("workflow".equals(type) && (workflowRef == null || !workflows.contains(workflowRef)))
                        errors.add("Workflow hook '" + text(hook, "id") + "' must reference a declared workflow.");
                }
            }
        }

        if (models.isArray()) for (JsonNode model : models) {
            String name = text(model, "name");
            JsonNode relationships = model.path("semantic").path("relationships");
            if (!relationships.isArray()) continue;
            for (JsonNode relationship : relationships) {
                String relationshipName = text(relationship, "name");
                String target = text(relationship, "target");
                if (target == null || !modelNames.contains(target))
                    errors.add("Relationship '" + relationshipName + "' on '" + name + "' targets unknown model '" + target + "'.");
                String sourceProperty = text(relationship, "sourceProperty");
                String targetProperty = text(relationship, "targetProperty");
                if (sourceProperty == null || targetProperty == null)
                    errors.add("Relationship '" + relationshipName + "' on '" + name + "' requires sourceProperty and targetProperty in v1.");
                else {
                    if (!containsProperty(model, sourceProperty))
                        errors.add("Relationship '" + relationshipName + "' source property '" + sourceProperty + "' does not exist on '" + name + "'.");
                    // The target version is selected at activation, so every declared version must
                    // satisfy the join: same target property, same type.
                    Set<String> targetTypes = new HashSet<>();
                    boolean missing = countModels(models, target) == 0;
                    for (JsonNode candidate : models) {
                        if (target == null || !target.equals(text(candidate, "name"))) continue;
                        if (!containsProperty(candidate, targetProperty)) missing = true;
                        else for (JsonNode property : candidate.path("properties"))
                            if (targetProperty.equals(text(property, "name"))) targetTypes.add(String.valueOf(text(property, "type")));
                    }
                    if (missing)
                        errors.add("Relationship '" + relationshipName + "' target property '" + targetProperty + "' does not exist on every version of '" + target + "'.");
                    if (targetTypes.size() > 1)
                        errors.add("Relationship '" + relationshipName + "' target property '" + targetProperty + "' has different types across versions of '" + target + "'.");
                }
            }
        }

        validateAssets(root, errors);
        validateMappings(root.path("mappings"), root.path("services"), errors);
        validateWorkflowServices(root.path("workflows"), services, errors);
        validateCredentialReferences(root.path("authentication"), errors);
        validateNoInlineSecrets(root, "$", errors);
        return errors;
    }



    /**
     * Database assets are optional. Once any is declared, every models[].integration.db.connectionRef
     * must name one, so a misspelt reference fails at compile time.
     */
    private static void validateAssets(JsonNode root, List<String> errors) {
        JsonNode assets = root.path("assets");
        if (assets.isMissingNode()) return;
        if (!assets.isArray() || assets.isEmpty()) {
            errors.add("assets must be a non-empty list when declared.");
            return;
        }
        Set<String> ids = index(assets, "asset", errors);
        for (JsonNode asset : assets) {
            String id = text(asset, "id");
            String kind = text(asset, "kind");
            if (!"postgres".equals(kind) && !"sqlserver".equals(kind))
                errors.add("Asset '" + id + "' must declare kind 'postgres' or 'sqlserver'.");
            String reference = text(asset, "connectionStringRef");
            if (reference == null || !reference.matches("secrets/[A-Za-z0-9._/-]+"))
                errors.add("Asset '" + id + "' connectionStringRef must be a host-owned reference such as 'secrets/name'.");
        }
        each(root.path("models"), model -> {
            String reference = text(model.path("integration").path("db"), "connectionRef");
            if (reference != null && !ids.contains(reference))
                errors.add("Model '" + text(model, "name") + "' references unknown asset '" + reference + "'.");
        });
    }

    private static void validateRequiredStructure(JsonNode root, List<String> errors) {
        Set<String> scalarTypes = Set.of("string", "boolean", "int32", "int64", "decimal", "float32", "float64", "uuid", "date", "time", "datetime", "binary", "object", "array");
        JsonNode models = root.path("models");
        if (models.isArray()) for (JsonNode model : models) {
            if (!model.isObject()) { errors.add("Each models entry must be an object."); continue; }
            for (String field : List.of("name", "classification", "version")) requireString(model, field, "models[]", errors);
            JsonNode properties = model.path("properties");
            if (!properties.isArray()) errors.add("Model '" + text(model, "name") + "' requires a properties array.");
            else for (JsonNode property : properties) {
                requireString(property, "name", "models[].properties[]", errors);
                if (property.has("semantic") && !property.path("semantic").isBoolean())
                    errors.add("Property '" + text(property, "name") + "' on model '" + text(model, "name") + "' semantic must be a boolean.");
                String type = text(property, "type");
                if (type == null || !scalarTypes.contains(type)) errors.add("Property '" + text(property, "name") + "' has an unsupported or missing scalar type '" + type + "'.");
            }
            if (!model.path("integration").isObject()) errors.add("Model '" + text(model, "name") + "' requires an integration object.");
            each(model.path("operations"), operation -> {
                requireString(operation, "id", "models[].operations[]", errors);
                requireString(operation, "type", "models[].operations[]", errors);
            });
            each(model.path("hooks"), hook -> {
                requireString(hook, "id", "models[].hooks[]", errors);
                requireString(hook, "type", "models[].hooks[]", errors);
            });
            each(model.path("semantic").path("relationships"), relationship -> {
                requireString(relationship, "name", "models[].semantic.relationships[]", errors);
                requireString(relationship, "target", "models[].semantic.relationships[]", errors);
                requireString(relationship, "cardinality", "models[].semantic.relationships[]", errors);
                if (relationship.has("sourceProperty")) requireString(relationship, "sourceProperty", "models[].semantic.relationships[]", errors);
                if (relationship.has("targetProperty")) requireString(relationship, "targetProperty", "models[].semantic.relationships[]", errors);
                Set<String> relationshipAliases = new HashSet<>();
                JsonNode plainRelationshipAliases = relationship.path("aliases");
                if (plainRelationshipAliases.isArray()) plainRelationshipAliases.forEach(alias -> {
                    if (alias.isTextual()) relationshipAliases.add(alias.asText().toLowerCase(Locale.ROOT));
                });
                JsonNode relationshipAliasWeights = relationship.path("aliasWeights");
                if (relationship.has("aliasWeights") && !relationshipAliasWeights.isObject())
                    errors.add("Relationship '" + text(model, "name") + "." + text(relationship, "name") + "' aliasWeights must be an object.");
                if (relationshipAliasWeights.isObject()) relationshipAliasWeights.fields().forEachRemaining(entry -> {
                    if (relationshipAliases.contains(entry.getKey().toLowerCase(Locale.ROOT)))
                        errors.add("Relationship alias '" + entry.getKey() + "' on '" + text(model, "name") + "." + text(relationship, "name") + "' is declared in both aliases and aliasWeights.");
                    if (!entry.getValue().isIntegralNumber() || entry.getValue().asInt() < 1 || entry.getValue().asInt() > 100)
                        errors.add("Relationship alias weight for '" + entry.getKey() + "' on '" + text(model, "name") + "." + text(relationship, "name") + "' must be an integer from 1 to 100.");
                });
            });
            JsonNode semantic = model.path("semantic");
            Set<String> plainAliases = new HashSet<>();
            JsonNode aliases = semantic.path("aliases");
            if (aliases.isArray()) aliases.forEach(alias -> {
                if (alias.isTextual()) plainAliases.add(alias.asText().toLowerCase(Locale.ROOT));
            });
            JsonNode aliasWeights = semantic.path("aliasWeights");
            if (semantic.has("aliasWeights") && !aliasWeights.isObject())
                errors.add("Model '" + text(model, "name") + "' semantic.aliasWeights must be an object.");
            if (aliasWeights.isObject()) aliasWeights.fields().forEachRemaining(entry -> {
                if (plainAliases.contains(entry.getKey().toLowerCase(Locale.ROOT)))
                    errors.add("Alias '" + entry.getKey() + "' on model '" + text(model, "name") + "' is declared in both aliases and aliasWeights.");
                if (!entry.getValue().isIntegralNumber() || entry.getValue().asInt() < 1 || entry.getValue().asInt() > 100)
                    errors.add("Alias weight for '" + entry.getKey() + "' on model '" + text(model, "name") + "' must be an integer from 1 to 100.");
            });
        }
        each(root.path("services"), item -> requireAll(item, List.of("id", "kind", "contract", "contractVersion"), "services[]", errors));
        each(root.path("authentication"), item -> requireAll(item, List.of("id", "type", "credentialRef"), "authentication[]", errors));
        each(root.path("workflows"), item -> requireAll(item, List.of("id", "engine", "workflowType"), "workflows[]", errors));
        each(root.path("mappings"), item -> requireAll(item, List.of("id", "kind", "source", "target"), "mappings[]", errors));
        each(root.path("extensions").path("foundgine.http").path("domains"), domain -> {
            requireString(domain, "id", "extensions.foundgine.http.domains[]", errors);
            requireString(domain, "baseUrlRef", "extensions.foundgine.http.domains[]", errors);
            each(domain.path("endpoints"), endpoint -> requireAll(endpoint, List.of("id", "method", "path"), "extensions.foundgine.http.endpoints[]", errors));
        });
    }

    private static void requireAll(JsonNode node, List<String> fields, String path, List<String> errors) {
        for (String field : fields) requireString(node, field, path, errors);
    }

    private static void validateStringMap(JsonNode node, String path, List<String> errors) {
        if (node == null || node.isMissingNode() || node.isNull()) return;
        if (!node.isObject()) { errors.add(path + " must be a mapping of string values."); return; }
        node.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual() || entry.getValue().asText().isBlank())
                errors.add(path + "." + entry.getKey() + " must be a non-empty string.");
        });
    }

    private static void validateMappings(JsonNode mappings, JsonNode services, List<String> errors) {
        if (!mappings.isArray()) return;
        for (JsonNode mapping : mappings) {
            String transformRef = text(mapping, "transformRef");
            if (transformRef == null) continue;
            boolean found = false;
            if (services.isArray()) for (JsonNode service : services) {
                if (transformRef.equals(text(service, "id")) && "transformation".equals(text(service, "kind"))) found = true;
            }
            if (!found) errors.add("Mapping '" + text(mapping, "id") + "' references missing or non-transformation service '" + transformRef + "'.");
        }
    }


    private static int countModels(JsonNode models, String name) {
        int count = 0;
        if (models.isArray()) for (JsonNode model : models) if (name.equals(text(model, "name"))) count++;
        return count;
    }

    private static void validateWorkflowServices(JsonNode workflows, Set<String> services, List<String> errors) {
        if (!workflows.isArray()) return;
        for (JsonNode workflow : workflows) {
            JsonNode activityServices = workflow.path("activityServiceRefs");
            if (activityServices.isArray()) for (JsonNode serviceRef : activityServices)
                if (serviceRef.isTextual() && !services.contains(serviceRef.asText()))
                    errors.add("Workflow '" + text(workflow, "id") + "' references unknown activity service '" + serviceRef.asText() + "'.");
        }
    }

    private static void validateCredentialReferences(JsonNode authentication, List<String> errors) {
        if (!authentication.isArray()) return;
        for (JsonNode item : authentication) {
            String reference = text(item, "credentialRef");
            if (reference != null && (reference.regionMatches(true, 0, "Bearer ", 0, 7)
                    || reference.contains("eyJ") || reference.contains("-----BEGIN")))
                errors.add("Authentication '" + text(item, "id") + "' credentialRef must be a host-owned reference, not credential material.");
        }
    }

    private static void validateUnknownFields(JsonNode root, List<String> errors) {
        check(root, "$", errors, "schemaVersion", "domain", "models", "services", "authentication", "workflows", "mappings", "extensions", "assets");
        each(root.path("assets"), item -> check(item, "assets[]", errors, "id", "kind", "connectionStringRef"));
        check(root.path("domain"), "domain", errors, "name", "namespace", "version", "description");
        JsonNode models = root.path("models");
        if (models.isArray()) for (JsonNode model : models) {
            check(model, "models[]", errors, "name", "classification", "version", "contractVersion", "description", "properties", "semantic", "integration", "operations", "hooks", "security");
            each(model.path("properties"), item -> check(item, "models[].properties[]", errors, "name", "type", "nullable", "description", "format", "itemType", "default", "classification", "semantic"));
            JsonNode semantic = model.path("semantic");
            check(semantic, "models[].semantic", errors, "description", "aliases", "aliasWeights", "relationships", "dimensions", "measures", "capabilities");
            each(semantic.path("relationships"), item -> check(item, "models[].semantic.relationships[]", errors, "name", "target", "cardinality", "sourceProperty", "targetProperty", "description", "aliases", "aliasWeights"));
            JsonNode integration = model.path("integration");
            check(integration, "models[].integration", errors, "db", "api");
            check(integration.path("db"), "models[].integration.db", errors, "connectionRef", "schema", "table", "key", "propertyMappings");
            check(integration.path("api"), "models[].integration.api", errors, "domainRef", "endpointRefs", "baseUrlRef", "authenticationRef");
            each(model.path("operations"), item -> {
                check(item, "models[].operations[]", errors, "id", "type", "inputContract", "outputContract", "endpointRef", "hookRefs", "requiredClaims", "timeout", "retry", "idempotencyKey", "pagination");
                check(item.path("retry"), "models[].operations[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
                check(item.path("pagination"), "models[].operations[].pagination", errors, "kind", "pageSize", "maxPages", "cursorParameter", "nextCursorPath");
            });
            each(model.path("hooks"), item -> {
                check(item, "models[].hooks[]", errors, "id", "type", "endpointRef", "serviceRef", "workflowRef", "inputContract", "outputContract", "timeout", "retry");
                check(item.path("retry"), "models[].hooks[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
            });
            JsonNode security = model.path("security");
            check(security, "models[].security", errors, "operations");
            JsonNode securedOperations = security.path("operations");
            if (securedOperations.isObject()) securedOperations.fields().forEachRemaining(entry ->
                    check(entry.getValue(), "models[].security.operations." + entry.getKey(), errors, "requiredClaims", "policyRef", "tenantRequired"));
        }
        each(root.path("services"), item -> check(item, "services[]", errors, "id", "kind", "contract", "contractVersion", "inputContract", "outputContract", "capabilities"));
        each(root.path("authentication"), item -> check(item, "authentication[]", errors, "id", "type", "credentialRef", "scopes", "providerRef"));
        each(root.path("workflows"), item -> check(item, "workflows[]", errors, "id", "engine", "workflowType", "inputContract", "outputContract", "activityServiceRefs"));
        each(root.path("mappings"), item -> check(item, "mappings[]", errors, "id", "kind", "source", "target", "transformRef", "required"));
        JsonNode http = root.path("extensions").path("foundgine.http");
        check(http, "extensions.foundgine.http", errors, "domains");
        each(http.path("domains"), domain -> {
            check(domain, "extensions.foundgine.http.domains[]", errors, "id", "baseUrlRef", "authenticationRef", "endpoints");
            each(domain.path("endpoints"), endpoint -> {
                check(endpoint, "extensions.foundgine.http.endpoints[]", errors, "id", "method", "path", "query", "headers", "requestContract", "responseContract", "pagination", "timeout", "retry", "idempotencyKey");
                check(endpoint.path("pagination"), "extensions.foundgine.http.endpoints[].pagination", errors, "kind", "pageSize", "maxPages", "cursorParameter", "nextCursorPath");
                check(endpoint.path("retry"), "extensions.foundgine.http.endpoints[].retry", errors, "maxAttempts", "initialDelay", "maxDelay", "retryOn");
            });
        });
    }

    private static void each(JsonNode array, java.util.function.Consumer<JsonNode> consumer) {
        if (array.isArray()) array.forEach(consumer);
    }

    private static void check(JsonNode object, String path, List<String> errors, String... allowed) {
        if (!object.isObject()) return;
        Set<String> names = Set.of(allowed);
        object.fieldNames().forEachRemaining(name -> {
            if (!names.contains(name)) errors.add("Unknown field '" + path + "." + name + "'.");
        });
    }

    private static boolean containsProperty(JsonNode model, String name) {
        JsonNode properties = model.path("properties");
        if (!properties.isArray()) return false;
        for (JsonNode property : properties) if (name.equals(text(property, "name"))) return true;
        return false;
    }

    private static Set<String> index(JsonNode items, String kind, List<String> errors) {
        Set<String> ids = new HashSet<>();
        if (!items.isArray()) return ids;
        for (JsonNode item : items) {
            String id = text(item, "id");
            if (id == null) errors.add("Each " + kind + " declaration requires an id.");
            else if (!ids.add(id)) errors.add("Duplicate " + kind + " id '" + id + "'.");
        }
        return ids;
    }

    private static void validateNoInlineSecrets(JsonNode node, String path, List<String> errors) {
        if (node.isObject()) {
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (SECRET_PROPERTY_NAMES.contains(name))
                    errors.add("Inline secret-bearing property '" + path + "." + name + "' is forbidden; use a host-owned reference.");
                validateNoInlineSecrets(node.get(name), path + "." + name, errors);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) validateNoInlineSecrets(node.get(i), path + "[" + i + "]", errors);
        }
    }

    private static void requireString(JsonNode node, String field, String path, List<String> errors) {
        if (text(node, field) == null) errors.add(path + "." + field + " is required and must be a non-empty string.");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }


    private static JsonNode normalize(JsonNode source) {
        ObjectNode document = source.deepCopy();
        JsonNode models = document.path("models");
        if (models.isArray()) for (JsonNode node : models) {
            if (!(node instanceof ObjectNode model)) continue;
            if (!model.hasNonNull("contractVersion") && model.hasNonNull("version"))
                model.put("contractVersion", model.path("version").asText());
            JsonNode properties = model.path("properties");
            if (properties.isArray()) for (JsonNode propertyNode : properties) {
                if (propertyNode instanceof ObjectNode property && !property.has("nullable"))
                    property.put("nullable", false);
            }
        }
        return document;
    }

    private static JsonNode sort(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            node.fields().forEachRemaining(entry -> sorted.put(entry.getKey(), entry.getValue()));
            sorted.forEach((key, value) -> result.set(key, sort(value)));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            node.forEach(value -> result.add(sort(value)));
            return result;
        }
        return node.deepCopy();
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte item : digest) result.append(String.format("%02x", item & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
