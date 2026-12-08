package com.foundgine.runtime.configuration;

import java.util.*;

/** Explicit host-owned registrations required before YAML-declared services and hooks can be activated. */
public final class FoundgineYamlHostBindings {
    private record Service(String kind, String contract, String version) {}
    private record Authentication(String type, String credentialRef) {}
    private record Endpoint(String domain, String id) {}
    private final Map<String, Service> services = new LinkedHashMap<>();
    private final Map<String, java.util.function.Supplier<?>> serviceResolvers = new LinkedHashMap<>();
    private final Map<String, Authentication> authentication = new LinkedHashMap<>();
    private final Set<Endpoint> endpoints = new LinkedHashSet<>();
    private final Set<String> workflows = new LinkedHashSet<>();
    private final Set<String> hooks = new LinkedHashSet<>();

    public FoundgineYamlHostBindings registerService(String id, String kind, String contract, String version) {
        putUnique(services, id, new Service(required(kind), required(contract), required(version))); return this;
    }
    /** Registers a host-DI resolver; it is invoked only by resolveService. */
    public FoundgineYamlHostBindings registerService(String id, String kind, String contract, String version,
            java.util.function.Supplier<?> resolver) {
        Objects.requireNonNull(resolver, "resolver");
        registerService(id, kind, contract, version);
        serviceResolvers.put(id, resolver);
        return this;
    }
    /** Connects a YAML service identity to the existing framework-neutral Foundgine service registry. */
    public <T> FoundgineYamlHostBindings registerService(String id, String kind, String contract, String version,
            com.foundgine.runtime.FoundgineServiceRegistry services, Class<T> serviceType) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(serviceType, "serviceType");
        return registerService(id, kind, contract, version, () -> services.getRequiredService(serviceType));
    }
    /** Resolves a validated host-owned service without constructing it from YAML. */
    public Object resolveService(String id, String kind, String contract, String version) {
        Service actual = services.get(id);
        if (actual == null || !actual.kind().equals(kind) || !actual.contract().equals(contract) || !actual.version().equals(version))
            throw new IllegalStateException("Host service '" + id + "' is not registered with the requested kind, contract and version.");
        var resolver = serviceResolvers.get(id);
        if (resolver == null) throw new IllegalStateException("Host service '" + id + "' has no host-DI resolver.");
        return Objects.requireNonNull(resolver.get(), "Host-DI resolver returned null for " + id);
    }
    public FoundgineYamlHostBindings registerAuthentication(String id, String type, String credentialRef) {
        putUnique(authentication, id, new Authentication(required(type), required(credentialRef))); return this;
    }
    public FoundgineYamlHostBindings registerEndpoint(String domainId, String endpointId) {
        if (!endpoints.add(new Endpoint(required(domainId), required(endpointId)))) throw new IllegalStateException("Endpoint is already registered.");
        return this;
    }
    public FoundgineYamlHostBindings registerWorkflow(String id) { addUnique(workflows, id); return this; }
    public FoundgineYamlHostBindings registerHook(String id) { addUnique(hooks, id); return this; }

    /** Fails closed unless every selected YAML requirement has an exact host registration. */
    public void validate(FoundgineYamlActivationPlan plan) {
        Objects.requireNonNull(plan, "plan");
        List<String> errors = new ArrayList<>();
        for (var required : plan.services()) {
            Service actual = services.get(required.id());
            if (actual == null || !actual.kind().equals(required.kind()) || !actual.contract().equals(required.contract()) || !actual.version().equals(required.contractVersion()))
                errors.add("Service '" + required.id() + "' is not registered by the host with the declared contract and version.");
        }
        for (var required : plan.authentication()) {
            Authentication actual = authentication.get(required.id());
            if (actual == null || !actual.type().equals(required.type()) || !actual.credentialRef().equals(required.credentialRef()))
                errors.add("Authentication '" + required.id() + "' is not registered by the host with the declared type and credential reference.");
        }
        for (var required : plan.endpoints()) if (!endpoints.contains(new Endpoint(required.domainId(), required.id())))
            errors.add("HTTP endpoint '" + required.domainId() + "/" + required.id() + "' is not registered by the host.");
        for (var required : plan.hooks()) {
            if (!hooks.contains(required.id())) errors.add("Hook '" + required.id() + "' is not registered by the host.");
            if (required.serviceRef() != null && !services.containsKey(required.serviceRef())) errors.add("Hook '" + required.id() + "' references an unregistered host service.");
            if (required.endpointRef() != null && endpoints.stream().noneMatch(e -> e.id().equals(required.endpointRef()))) errors.add("Hook '" + required.id() + "' references an unregistered host endpoint.");
            if (required.workflowRef() != null && !workflows.contains(required.workflowRef())) errors.add("Hook '" + required.id() + "' references an unregistered host workflow.");
        }
        if (!errors.isEmpty()) throw new FoundgineYamlConfigurationException(errors);
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Value must not be empty.");
        return value;
    }
    private static <T> void putUnique(Map<String, T> target, String id, T value) {
        id = required(id); if (target.putIfAbsent(id, value) != null) throw new IllegalStateException("Host binding '" + id + "' is already registered.");
    }
    private static void addUnique(Set<String> target, String id) {
        if (!target.add(required(id))) throw new IllegalStateException("Host binding is already registered.");
    }
}
