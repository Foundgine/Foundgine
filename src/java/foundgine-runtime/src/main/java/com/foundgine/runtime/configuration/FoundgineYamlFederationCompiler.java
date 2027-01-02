package com.foundgine.runtime.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Compiles provider-neutral federation declarations in extensions.foundgine.federation. */
public final class FoundgineYamlFederationCompiler {
    private FoundgineYamlFederationCompiler() {}

    /** Combines federation ownership with the existing integration compiler's source and operation bindings. */
    public static FoundgineYamlFederationExecutionPlan compileExecutionPlan(FoundgineYamlCompilation compilation) {
        return compileExecutionPlan(compilation, null);
    }

    public static FoundgineYamlFederationExecutionPlan compileExecutionPlan(
            FoundgineYamlCompilation compilation, Map<String, String> selectedVersions) {
        var federation = compile(compilation);
        var activation = FoundgineYamlConfigurationCompiler.createActivationPlan(compilation, selectedVersions);
        var integrations = FoundgineYamlIntegrationCompiler.compile(compilation, selectedVersions);
        Map<String, String> owners = new HashMap<>();
        for (var domain : federation.domains()) for (var model : domain.models())
            owners.put(key(model.name(), model.version()), domain.id());
        List<FoundgineYamlFederationExecutionPlan.ModelBinding> bindings = new ArrayList<>();
        for (var model : activation.models()) {
            if (!owners.containsKey(key(model.name(), model.version())))
                throw new FoundgineYamlConfigurationException(List.of("Activated model '" + model.name() + "@" + model.version() + "' has no federation owner."));
            bindings.add(new FoundgineYamlFederationExecutionPlan.ModelBinding(model.name(), model.version(), model.classification()));
        }
        List<FoundgineYamlFederationExecutionPlan.DomainBinding> domains = new ArrayList<>();
        for (var domain : federation.domains()) {
            List<FoundgineYamlFederationExecutionPlan.ModelBinding> owned = bindings.stream()
                    .filter(model -> domain.id().equalsIgnoreCase(owners.get(key(model.name(), model.version())))).toList();
            domains.add(new FoundgineYamlFederationExecutionPlan.DomainBinding(domain.id(), owned));
        }
        return new FoundgineYamlFederationExecutionPlan(compilation.fingerprint(), federation, domains, integrations);
    }

    public static FoundgineYamlFederationPlan compile(FoundgineYamlCompilation compilation) {
        if (compilation == null) throw new IllegalArgumentException("compilation is required");
        JsonNode root = compilation.document();
        JsonNode declaration = root.path("extensions").path("foundgine.federation");
        if (!declaration.isObject()) throw new FoundgineYamlConfigurationException(List.of(
                "extensions.foundgine.federation is required to compile a federation plan."));
        List<String> errors = new ArrayList<>();
        checkFields(declaration, "extensions.foundgine.federation", errors, "domains", "identities", "relationships", "workflows", "entries");
        if (!declaration.path("domains").isArray()) errors.add("Federation domains must be a list.");
        if (!declaration.path("identities").isArray()) errors.add("Federation identities must be a list.");
        if (!declaration.path("relationships").isArray()) errors.add("Federation relationships must be a list.");
        if (declaration.has("workflows") && !declaration.path("workflows").isArray()) errors.add("Federation workflows must be a list.");
        Map<String, JsonNode> models = new HashMap<>();
        for (JsonNode model : root.path("models")) models.put(key(value(model, "name"), value(model, "version")), model);

        List<FoundgineYamlFederationPlan.Domain> domains = new ArrayList<>();
        Set<String> domainIds = new HashSet<>();
        Map<String, String> owners = new HashMap<>();
        for (JsonNode domain : declaration.path("domains")) {
            checkFields(domain, "federation.domains[]", errors, "id", "models");
            String id = value(domain, "id");
            if (id == null) { errors.add("Federation domain id is required."); continue; }
            if (!domainIds.add(norm(id))) errors.add("Duplicate federation domain '" + id + "'.");
            List<FoundgineYamlFederationPlan.ModelReference> references = new ArrayList<>();
            for (JsonNode modelRef : domain.path("models")) {
                checkFields(modelRef, "federation.domains[].models[]", errors, "name", "version");
                String name = value(modelRef, "name"), version = value(modelRef, "version");
                if (name == null || version == null) { errors.add("Federation domain '" + id + "' model references require name and version."); continue; }
                String modelKey = key(name, version);
                if (!models.containsKey(modelKey)) errors.add("Federation domain '" + id + "' references unknown model '" + modelKey + "'.");
                String previous = owners.putIfAbsent(modelKey, id);
                if (previous != null) errors.add("Model '" + modelKey + "' is owned by both '" + previous + "' and '" + id + "'.");
                references.add(new FoundgineYamlFederationPlan.ModelReference(name, version));
            }
            if (references.isEmpty()) errors.add("Federation domain '" + id + "' must own at least one model version.");
            domains.add(new FoundgineYamlFederationPlan.Domain(id, references));
        }
        for (String modelKey : models.keySet()) if (!owners.containsKey(modelKey)) errors.add("Model '" + modelKey + "' has no federation domain owner.");

        List<FoundgineYamlFederationPlan.FederatedIdentity> identities = new ArrayList<>();
        Set<String> identityNames = new HashSet<>();
        for (JsonNode identity : declaration.path("identities")) {
            checkFields(identity, "federation.identities[]", errors, "name", "canonical", "owner", "anchors");
            String name = value(identity, "name"), canonical = value(identity, "canonical"), owner = value(identity, "owner");
            if (name == null || canonical == null || owner == null) { errors.add("Federated identities require name, canonical and owner."); continue; }
            if (!identityNames.add(norm(name))) errors.add("Duplicate federated identity '" + name + "'.");
            if (!domainIds.contains(norm(owner))) errors.add("Federated identity '" + name + "' references unknown owner domain '" + owner + "'.");
            List<FoundgineYamlFederationPlan.IdentityAnchor> anchors = new ArrayList<>();
            for (JsonNode anchor : identity.path("anchors")) {
                checkFields(anchor, "federation.identities[].anchors[]", errors, "domain", "model", "version", "property");
                String domain = value(anchor, "domain"), model = value(anchor, "model"), version = value(anchor, "version"), property = value(anchor, "property");
                if (domain == null || model == null || version == null || property == null) { errors.add("Identity '" + name + "' anchors require domain, model, version and property."); continue; }
                String modelKey = key(model, version);
                if (!domainIds.contains(norm(domain))) errors.add("Identity '" + name + "' anchor references unknown domain '" + domain + "'.");
                if (!norm(domain).equals(norm(owners.get(modelKey)))) errors.add("Identity '" + name + "' anchor '" + domain + "/" + modelKey + "' does not match declared model ownership.");
                JsonNode modelNode = models.get(modelKey);
                if (modelNode != null && !containsProperty(modelNode, property)) errors.add("Identity '" + name + "' anchor references unknown property '" + modelKey + "." + property + "'.");
                anchors.add(new FoundgineYamlFederationPlan.IdentityAnchor(domain, model, version, property));
            }
            if (anchors.stream().noneMatch(a -> norm(a.domain()).equals(norm(owner)))) errors.add("Identity '" + name + "' must have an anchor in its owner domain '" + owner + "'.");
            if (anchors.stream().map(a -> norm(a.domain())).distinct().count() < 2) errors.add("Identity '" + name + "' must connect at least two domains.");
            identities.add(new FoundgineYamlFederationPlan.FederatedIdentity(name, canonical, owner, anchors));
        }

        List<FoundgineYamlFederationPlan.FederatedRelationship> relationships = new ArrayList<>();
        Set<String> relationshipNames = new HashSet<>();
        for (JsonNode relation : declaration.path("relationships")) {
            checkFields(relation, "federation.relationships[]", errors, "name", "identity", "target", "cardinality", "description");
            JsonNode relationTarget = relation.path("target");
            if (relationTarget.isObject()) checkFields(relationTarget, "federation.relationships[].target", errors, "domain", "model", "version");
            String name = value(relation, "name"), identity = value(relation, "identity");
            JsonNode target = relation.path("target");
            String domain = value(target, "domain"), model = value(target, "model"), version = value(target, "version");
            String cardinality = value(relation, "cardinality");
            if (name == null || identity == null || domain == null || model == null || version == null || cardinality == null) {
                errors.add("Federation relationships require name, identity, target.domain/model/version and cardinality."); continue;
            }
            if (!relationshipNames.add(norm(name))) errors.add("Duplicate federated relationship '" + name + "'.");
            if (!identityNames.contains(norm(identity))) errors.add("Relationship '" + name + "' references unknown identity '" + identity + "'.");
            if (!norm(domain).equals(norm(owners.get(key(model, version)))) || !models.containsKey(key(model, version)))
                errors.add("Relationship '" + name + "' target '" + domain + "/" + key(model, version) + "' is not owned by that domain.");
            if (!cardinality.equals("one") && !cardinality.equals("many")) errors.add("Relationship '" + name + "' cardinality must be 'one' or 'many'.");
            relationships.add(new FoundgineYamlFederationPlan.FederatedRelationship(name, identity, domain, model, version, cardinality));
        }
        List<FoundgineYamlFederationPlan.FederatedWorkflow> workflows = new ArrayList<>();
        Set<String> workflowNames = new HashSet<>();
        for (JsonNode workflow : declaration.path("workflows")) {
            checkFields(workflow, "federation.workflows[]", errors, "name", "version", "intent", "subject", "domains", "execution", "output", "consistency");
            if (workflow.has("consistency")) {
                JsonNode levels = workflow.path("consistency");
                if (!levels.isObject()) errors.add("federation.workflows[].consistency must be a mapping.");
                else {
                    checkFields(levels, "federation.workflows[].consistency", errors, "default", "domains");
                    if (levels.has("default") && !Set.of("cached", "verified").contains(levels.path("default").asText()))
                        errors.add("Consistency must be 'cached' or 'verified'.");
                    levels.path("domains").fields().forEachRemaining(level -> {
                        boolean used = false;
                        for (JsonNode domain : workflow.path("domains")) used |= domain.asText().equalsIgnoreCase(level.getKey());
                        if (!used) errors.add("Consistency names domain '" + level.getKey() + "', which the workflow does not use.");
                        if (!Set.of("cached", "verified").contains(level.getValue().asText())) errors.add("Consistency must be 'cached' or 'verified'.");
                    });
                }
            }
            String workflowName = value(workflow, "name"), workflowVersion = value(workflow, "version");
            JsonNode intent = workflow.path("intent"), subject = workflow.path("subject");
            JsonNode execution = workflow.path("execution"), output = workflow.path("output");
            if (workflowName == null || workflowVersion == null || !intent.isObject() || !subject.isObject() || !execution.isObject() || !output.isObject()) {
                errors.add("Federation workflows require name, version, intent, subject, execution and output mappings."); continue;
            }
            if (!workflowNames.add(key(workflowName, workflowVersion))) errors.add("Duplicate federation workflow '" + workflowName + "@" + workflowVersion + "'.");
            checkFields(intent, "federation.workflows[].intent", errors, "name", "description");
            checkFields(subject, "federation.workflows[].subject", errors, "identity", "domain", "capability");
            checkFields(execution, "federation.workflows[].execution", errors, "mode", "combine", "maxSteps");
            checkFields(output, "federation.workflows[].output", errors, "entity", "fields");
            String intentName = value(intent, "name"), intentDescription = value(intent, "description");
            String subjectIdentity = value(subject, "identity"), subjectDomain = value(subject, "domain"), capability = value(subject, "capability");
            String mode = value(execution, "mode"), combine = value(execution, "combine");
            int maxSteps = execution.path("maxSteps").canConvertToInt() ? execution.path("maxSteps").asInt() : 0;
            String outputEntity = value(output, "entity");
            if (intentName == null || intentDescription == null || subjectIdentity == null || subjectDomain == null || capability == null
                    || mode == null || combine == null || outputEntity == null || maxSteps < 1 || maxSteps > 64)
                errors.add("Federation workflow '" + workflowName + "' has missing or invalid intent, subject, execution or output values.");
            if (subjectIdentity != null && !identityNames.contains(norm(subjectIdentity))) errors.add("Workflow '" + workflowName + "' references unknown identity '" + subjectIdentity + "'.");
            if (subjectDomain != null && !domainIds.contains(norm(subjectDomain))) errors.add("Workflow '" + workflowName + "' references unknown subject domain '" + subjectDomain + "'.");
            List<String> allowedDomains = new ArrayList<>();
            for (JsonNode domain : workflow.path("domains")) if (domain.isTextual()) allowedDomains.add(domain.asText());
            if (allowedDomains.isEmpty()) errors.add("Workflow '" + workflowName + "' must declare at least one participating domain.");
            for (String allowedDomain : allowedDomains) if (!domainIds.contains(norm(allowedDomain))) errors.add("Workflow '" + workflowName + "' references unknown domain '" + allowedDomain + "'.");
            if (subjectDomain != null && allowedDomains.stream().noneMatch(x -> x.equalsIgnoreCase(subjectDomain))) errors.add("Workflow '" + workflowName + "' subject domain '" + subjectDomain + "' must be in its participating domains.");
            if (subjectIdentity != null && subjectDomain != null) identities.stream().filter(x -> x.name().equalsIgnoreCase(subjectIdentity)).findFirst().ifPresent(identity -> {
                if (!identity.owner().equalsIgnoreCase(subjectDomain)) errors.add("Workflow '" + workflowName + "' subject domain must own identity '" + subjectIdentity + "'.");
            });
            if (!"derived".equals(mode) && !"explicit".equals(mode)) errors.add("Workflow '" + workflowName + "' execution.mode must be 'derived' or 'explicit'.");
            if (combine == null || !List.of("intersect", "union", "merge").contains(combine)) errors.add("Workflow '" + workflowName + "' execution.combine must be intersect, union or merge.");
            List<FoundgineYamlFederationPlan.OutputField> outputFields = new ArrayList<>();
            for (JsonNode field : output.path("fields")) {
                checkFields(field, "federation.workflows[].output.fields[]", errors, "name", "from");
                String fieldName = value(field, "name"), from = value(field, "from");
                if (fieldName == null || from == null) errors.add("Workflow '" + workflowName + "' output fields require name and from.");
                else outputFields.add(new FoundgineYamlFederationPlan.OutputField(fieldName, from));
            }
            if (outputFields.isEmpty()) errors.add("Workflow '" + workflowName + "' must declare at least one output field.");
            if (intentName != null && intentDescription != null && subjectIdentity != null && subjectDomain != null && capability != null
                    && mode != null && combine != null && outputEntity != null && maxSteps >= 1 && maxSteps <= 64)
                workflows.add(new FoundgineYamlFederationPlan.FederatedWorkflow(workflowName, workflowVersion, intentName,
                        intentDescription, subjectIdentity, subjectDomain, capability, allowedDomains, mode, combine, maxSteps, outputEntity, outputFields));
        }

        // Entries: one public name that routes an intent to the least busy workflow able to process it (first listed wins ties).
        List<FoundgineYamlFederationPlan.FederatedEntry> entries = new ArrayList<>();
        Set<String> entryNames = new HashSet<>();
        if (declaration.has("entries") && !declaration.path("entries").isArray()) errors.add("Federation entries must be a list.");
        for (JsonNode entry : declaration.path("entries")) {
            if (!entry.isObject()) { errors.add("Federation entries must be objects."); continue; }
            checkFields(entry, "federation.entries[]", errors, "name", "routes");
            String entryName = value(entry, "name");
            if (entryName == null) { errors.add("Federation entries require a name."); continue; }
            if (!entryNames.add(norm(entryName))) errors.add("Duplicate federation entry '" + entryName + "'.");
            if (workflows.stream().anyMatch(w -> norm(w.name()).equals(norm(entryName)))) errors.add("Entry '" + entryName + "' has the same name as a workflow; an entry must not route to itself.");
            if (!entry.path("routes").isArray() || entry.path("routes").isEmpty()) { errors.add("Entry '" + entryName + "' must list at least one route."); continue; }
            List<String> routes = new ArrayList<>();
            for (JsonNode routeNode : entry.path("routes")) {
                String route = routeNode.isTextual() && !routeNode.asText().isBlank() ? routeNode.asText() : null;
                if (route == null) { errors.add("Entry '" + entryName + "' routes must be workflow names."); continue; }
                if (routes.stream().anyMatch(r -> norm(r).equals(norm(route)))) errors.add("Entry '" + entryName + "' lists route '" + route + "' more than once.");
                else if (workflows.stream().noneMatch(w -> norm(w.name()).equals(norm(route)))) errors.add("Entry '" + entryName + "' routes to unknown workflow '" + route + "'.");
                routes.add(route);
            }
            long identityCount = workflows.stream().filter(w -> routes.stream().anyMatch(r -> norm(r).equals(norm(w.name()))))
                    .map(w -> norm(w.subjectIdentity())).distinct().count();
            if (identityCount > 1) errors.add("Entry '" + entryName + "' must route to workflows that share one subject identity.");
            entries.add(new FoundgineYamlFederationPlan.FederatedEntry(entryName, routes));
        }

        if (!errors.isEmpty()) throw new FoundgineYamlConfigurationException(errors);
        return new FoundgineYamlFederationPlan(compilation.fingerprint(), domains, identities, relationships, workflows, entries);
    }

    private static void checkFields(JsonNode object, String path, List<String> errors, String... allowed) {
        if (!object.isObject()) return;
        Set<String> names = Set.of(allowed);
        object.fieldNames().forEachRemaining(name -> {
            if (!names.contains(name)) errors.add("Unknown field '" + path + "." + name + "'.");
        });
    }
    private static boolean containsProperty(JsonNode model, String property) {
        for (JsonNode item : model.path("properties")) if (property.equalsIgnoreCase(value(item, "name"))) return true;
        return false;
    }
    private static String value(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }
    private static String key(String name, String version) { return norm(name) + "@" + norm(version); }
    private static String norm(String value) { return value == null ? "" : value.toLowerCase(Locale.ROOT); }
}
