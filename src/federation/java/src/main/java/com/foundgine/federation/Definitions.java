package com.foundgine.federation;

import com.foundgine.workflow.IntentDomainMetadata;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlFederationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlFederationExecutionPlan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads and validates the whole federation: domains, integration contract, callers and workflows. */
public final class Definitions {
    private Definitions() {}

    public record Alias(String value, double weight) {}
    public record Property(String name, String type) {}
    public record Relationship(String name, String target, String cardinality, String sourceProperty, String targetProperty) {}
    public record Model(String name, String version, String description, List<Alias> aliases, List<Property> properties,
                        List<Relationship> relationships) {
        public Property property(String n) { return properties.stream().filter(p -> p.name().equals(n)).findFirst().orElse(null); }
        public Relationship relationship(String n) { return relationships.stream().filter(r -> r.name().equals(n)).findFirst().orElse(null); }
    }
    public record Predicate(String property, String op, String value, List<String> values) {}
    public record Measure(String name, String kind, String property, List<String> requiredClaims) {}
    public record Capability(String name, String version, String kind, String model, String description, List<Alias> aliases,
                             List<String> intentExamples, List<String> requiredClaims, List<Predicate> where,
                             String identity, List<Measure> measures) {}
    public record Domain(String name, String namespace, String version, String description, String host, String endpoint,
                         String fingerprint, List<Model> models, List<Capability> capabilities,
                         Map<String, Map<String, List<Map<String, String>>>> tenantData, String identityRegister) {
        public Domain(String name, String namespace, String version, String description, String host, String endpoint,
                      String fingerprint, List<Model> models, List<Capability> capabilities,
                      Map<String, Map<String, List<Map<String, String>>>> tenantData) {
            this(name, namespace, version, description, host, endpoint, fingerprint, models, capabilities, tenantData, null);
        }
        /** The rows this domain holds for one tenant; a tenant without data sees none. */
        public Map<String, List<Map<String, String>>> dataFor(String tenant) { return tenantData.getOrDefault(tenant, Map.of()); }
        public Model model(String n) { return models.stream().filter(m -> m.name().equals(n)).findFirst().orElse(null); }
        public Model model(String n, String v) { return models.stream().filter(m -> m.name().equals(n) && m.version().equals(v)).findFirst().orElse(null); }
        public Capability capability(String n) { return capabilities.stream().filter(c -> c.name().equals(n)).findFirst().orElse(null); }
    }
    /** A development caller. {@code tenant} is the tenant whose domain data the caller may read. */
    public record Caller(String name, String token, List<String> claims, String tenant) {}

    /** The tenant of {@code data.yaml} and of development callers that do not name one. {@code data.<tenant>.yaml} adds another tenant. */
    public static final String DEFAULT_TENANT = "dev-tenant";
    public record Federation(Path root, String name, String version, List<Domain> domains,
                             List<Caller> callers, FoundgineYamlFederationExecutionPlan runtimePlan, Set<String> tenants) {
        /** Without a declared tenant list every tenant is accepted. */
        public Federation(Path root, String name, String version, List<Domain> domains, List<Caller> callers,
                          FoundgineYamlFederationExecutionPlan runtimePlan) {
            this(root, name, version, domains, callers, runtimePlan, Set.of());
        }

        /** False only for a tenant missing from a declared list. A tenant with no data yet is still valid. */
        public boolean admitsTenant(String tenant) { return tenants.isEmpty() || tenants.contains(tenant); }

        public List<com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedIdentity> identities() { return runtimePlan.federation().identities(); }
        public List<com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedRelationship> relationships() { return runtimePlan.federation().relationships(); }
        public List<com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow> workflows() { return runtimePlan.federation().workflows(); }
        public List<com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedEntry> entries() { return runtimePlan.federation().entries(); }
        public com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedEntry entry(String n) { return entries().stream().filter(e -> e.name().equals(n)).findFirst().orElse(null); }
        public com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedIdentity identity(String n) { return identities().stream().filter(i -> i.name().equals(n)).findFirst().orElse(null); }
        public Domain domain(String n) { return domains.stream().filter(d -> d.name().equals(n)).findFirst().orElse(null); }
        public Caller callerByName(String n) { return callers.stream().filter(c -> c.name().equals(n)).findFirst().orElse(null); }
        /** Compares every configured token in constant time per comparison, so a mismatch position does not leak. */
        public Caller callerByToken(String t) {
            var given = t.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Caller found = null;
            for (var c : callers)
                if (java.security.MessageDigest.isEqual(c.token().getBytes(java.nio.charset.StandardCharsets.UTF_8), given) && found == null) found = c;
            return found;
        }
        public com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow workflow(String n) { return workflows().stream().filter(w -> w.name().equals(n)).findFirst().orElse(null); }
    }

    public static Federation load(Path definitionsRoot) {
        var root = definitionsRoot.toAbsolutePath().normalize();
        var enterprise = map(read(root.resolve("integration/enterprise.yaml")), "enterprise.yaml");
        if (!"1".equals(str(enterprise, "schemaVersion"))) throw invalid("enterprise.yaml: schemaVersion must be 1");
        var fed = map(enterprise.get("federation"), "federation");
        var domains = new ArrayList<Domain>();
        for (var ref : maps(enterprise.get("domains"), "domains")) {
            var dir = root.resolve(req(ref, "path")).normalize();
            if (!dir.startsWith(root)) throw invalid("domain path escapes the definitions root");
            domains.add(loadDomain(dir, req(ref, "name"), req(ref, "host"), req(ref, "endpoint")));
        }
        var runtimeCompilation = FoundgineYamlConfigurationCompiler.compileFile(root.resolve("federation.yaml"));
        var runtimePlan = FoundgineYamlFederationCompiler.compileExecutionPlan(runtimeCompilation);
        var callers = new ArrayList<Caller>();
        var registry = map(read(root.resolve(req(enterprise, "callers"))), "callers");
        var tenants = Set.copyOf(strings(registry.get("tenants")));
        for (var c : maps(registry.get("callers"), "callers"))
            callers.add(new Caller(req(c, "name"), req(c, "token"), strings(c.get("claims")), str(c, "tenant") == null ? DEFAULT_TENANT : str(c, "tenant")));
        var platformErrors = PlatformRules.check(root, enterprise, maps(enterprise.get("domains"), "domains"));
        platformErrors.addAll(CaptureRules.check(root, enterprise));
        if (!platformErrors.isEmpty()) throw invalid("platform rules failed:\n" + String.join("\n", platformErrors));
        var federation = new Federation(root, req(fed, "name"), req(fed, "version"), List.copyOf(domains), List.copyOf(callers), runtimePlan, tenants);
        for (var caller : callers)
            if (!federation.admitsTenant(caller.tenant())) throw invalid("caller " + caller.name() + " names an undeclared tenant " + caller.tenant());
        validate(federation);
        GeneratedFederationCatalog.validate(federation);
        return federation;
    }

    static Domain loadDomain(Path dir, String expectedName, String host, String endpoint) {
        var domainText = text(dir.resolve("domain.yaml"));
        var modelText = text(dir.resolve("model.yaml"));
        var doc = map(Yaml.parse(domainText), "domain.yaml");
        var header = map(doc.get("domain"), "domain");
        var name = req(header, "name");
        if (!name.equals(expectedName)) throw invalid("domain '" + name + "' is registered as '" + expectedName + "'");
        var models = new ArrayList<Model>();
        for (var m : maps(map(Yaml.parse(modelText), "model.yaml").get("models"), "models")) {
            var semantic = m.get("semantic") == null ? Map.<String, Object>of() : map(m.get("semantic"), "semantic");
            var props = new ArrayList<Property>();
            for (var p : maps(m.get("properties"), "properties")) props.add(new Property(req(p, "name"), req(p, "type")));
            var rels = new ArrayList<Relationship>();
            for (var r : maps(semantic.get("relationships"), "relationships"))
                rels.add(new Relationship(req(r, "name"), req(r, "target"), req(r, "cardinality"), req(r, "sourceProperty"), req(r, "targetProperty")));
            models.add(new Model(req(m, "name"), req(m, "version"), str(m, "description"), aliases(semantic.get("aliases")),
                    List.copyOf(props), List.copyOf(rels)));
        }
        var caps = new ArrayList<Capability>();
        for (var c : maps(doc.get("capabilities"), "capabilities")) {
            var where = new ArrayList<Predicate>();
            for (var p : maps(c.get("where"), "where"))
                where.add(new Predicate(req(p, "property"), req(p, "op"), str(p, "value"), strings(p.get("values"))));
            var measures = new ArrayList<Measure>();
            for (var m : maps(c.get("measures"), "measures")) {
                String kind = m.containsKey("value") ? "value" : m.containsKey("sum") ? "sum" : m.containsKey("count") ? "count"
                        : m.containsKey("collect") ? "collect" : null;
                if (kind == null) throw invalid("measure '" + str(m, "name") + "' needs value, sum, count or collect");
                measures.add(new Measure(req(m, "name"), kind, kind.equals("count") ? null : req(m, kind), strings(m.get("requiredClaims"))));
            }
            caps.add(new Capability(req(c, "name"), req(c, "version"), req(c, "kind"), req(c, "model"), str(c, "description"),
                    aliases(c.get("aliases")), strings(c.get("intentExamples")), strings(c.get("requiredClaims")),
                    List.copyOf(where), req(c, "identity"), List.copyOf(measures)));
        }
        var tenantData = new LinkedHashMap<String, Map<String, List<Map<String, String>>>>();
        var dataPath = dir.resolve("data.yaml");
        if (Files.exists(dataPath)) tenantData.put(DEFAULT_TENANT, readData(dataPath));
        // data.<tenant>.yaml holds another tenant's rows; the domain serves a caller only its own tenant's file.
        try (var files = Files.list(dir)) {
            for (var path : files.filter(p -> p.getFileName().toString().matches("data\\..*\\.yaml")).sorted().toList()) {
                var file = path.getFileName().toString();
                var tenant = file.substring("data.".length(), file.length() - ".yaml".length());
                if (tenant.isEmpty() || tenantData.containsKey(tenant)) throw invalid("duplicate or empty tenant data file " + file);
                tenantData.put(tenant, readData(path));
            }
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        return new Domain(name, str(header, "namespace"), req(header, "version"), str(header, "description"), host, endpoint,
                fingerprint(domainText, modelText), List.copyOf(models), List.copyOf(caps), tenantData, str(doc, "identityRegister"));
    }

    private static Map<String, List<Map<String, String>>> readData(Path path) {
        var data = new LinkedHashMap<String, List<Map<String, String>>>();
        for (var e : map(map(read(path), path.getFileName().toString()).get("data"), "data").entrySet()) {
            var list = new ArrayList<Map<String, String>>();
            for (var row : maps(e.getValue(), "data rows")) {
                var r = new LinkedHashMap<String, String>();
                row.forEach((k, v) -> r.put(k, v == null ? null : v.toString()));
                list.add(r);
            }
            data.put(e.getKey(), List.copyOf(list));
        }
        return data;
    }

    /** Whole-integration validation: every reference resolves and every capability lands on a declared identity anchor. */
    static void validate(Federation f) {
        var names = new HashSet<String>();
        for (var d : f.domains()) {
            if (!names.add(d.name())) throw invalid("duplicate domain '" + d.name() + "'");
            var capNames = new HashSet<String>();
            for (var c : d.capabilities()) {
                var where = d.name() + "." + c.name();
                if (!capNames.add(c.name())) throw invalid("duplicate capability " + where);
                if (!Set.of("entity", "filter", "records").contains(c.kind())) throw invalid(where + ": kind must be entity, filter or records");
                var model = d.model(c.model());
                if (model == null) throw invalid(where + ": unknown model " + c.model());
                for (var p : c.where()) {
                    if (model.property(p.property()) == null) throw invalid(where + ": unknown property " + p.property());
                    if (!Set.of("eq", "ne", "in", "before", "after").contains(p.op())) throw invalid(where + ": unsupported op " + p.op());
                    if (p.op().equals("in") ? p.values().isEmpty() : p.value() == null) throw invalid(where + ": predicate needs a value");
                }
                var measureNames = new HashSet<String>();
                for (var m : c.measures()) {
                    if (!measureNames.add(m.name())) throw invalid(where + ": duplicate measure " + m.name());
                    if (m.property() != null && model.property(m.property()) == null) throw invalid(where + ": unknown property " + m.property());
                }
                if (c.kind().equals("records") && (!c.where().isEmpty() || model.property(c.identity()) == null
                        || c.measures().stream().anyMatch(m -> !m.kind().equals("value"))
                        || d.capabilities().stream().filter(x -> x.kind().equals("records") && x.model().equals(c.model())).count() > 1))
                    throw invalid(where + ": a records capability is the only one for its model, has no predicate, is keyed by its own property and has only value measures");
                // Only a listing leaves fields out, and never the key that identifies and pages its rows.
                if (c.measures().stream().anyMatch(m -> !m.requiredClaims().isEmpty() && (!c.kind().equals("records") || c.identity().equals(m.property()))))
                    throw invalid(where + ": only a records capability can restrict a field, and not its key");
                if (c.kind().equals("filter") && c.aliases().isEmpty()) throw invalid(where + ": filter capabilities need aliases");
                resolveIdentityTarget(d, model, c.identity(), where);
            }
            for (var m : d.models()) for (var r : m.relationships()) {
                var target = d.model(r.target());
                if (target == null || m.property(r.sourceProperty()) == null || target.property(r.targetProperty()) == null)
                    throw invalid(d.name() + "." + m.name() + "." + r.name() + ": relationship does not resolve");
            }
        }
        for (var i : f.identities()) {
            if (f.domain(i.owner()) == null) throw invalid("identity " + i.name() + ": unknown owner " + i.owner());
            var seen = new HashSet<String>();
            for (var a : i.anchors()) {
                var d = f.domain(a.domain());
                if (d == null || d.model(a.model(), a.version()) == null || d.model(a.model(), a.version()).property(a.property()) == null)
                    throw invalid("identity " + i.name() + ": anchor " + a.domain() + "." + a.model() + "." + a.property() + " does not resolve");
                if (!seen.add(a.domain())) throw invalid("identity " + i.name() + ": one anchor per domain");
            }
        }
        // "Model.Property" listing every subject a domain knows; without it the domain cannot tell unknown from none.
        // The model may differ from the anchor's (rows name customers the register must also hold); the property may not.
        for (var d : f.domains()) {
            if (d.identityRegister() == null) continue;
            var register = d.identityRegister().split("\\.");
            if (register.length != 2
                    || f.identities().stream().flatMap(i -> i.anchors().stream())
                            .noneMatch(a -> a.domain().equals(d.name()) && a.property().equals(register[1]))
                    || d.models().stream().noneMatch(m -> m.name().equals(register[0]) && m.property(register[1]) != null))
                throw invalid(d.name() + ": identityRegister " + d.identityRegister() + " does not name the domain's identity property");
        }
        for (var r : f.relationships()) {
            var d = f.domain(r.domain());
            if (f.identity(r.identity()) == null || d == null || d.model(r.model(), r.version()) == null)
                throw invalid("contract relationship " + r.name() + " does not resolve");
        }
        var tokens = new HashSet<String>();
        for (var c : f.callers()) if (!tokens.add(c.token())) throw invalid("duplicate caller token");
        for (var w : f.workflows()) {
            var identity = f.identity(w.subjectIdentity());
            if (identity == null) throw invalid(w.name() + ": unknown subject identity " + w.subjectIdentity());
            for (var dn : w.domains()) {
                var d = f.domain(dn);
                if (d == null) throw invalid(w.name() + ": unknown domain " + dn);
                var anchor = identity.anchors().stream().filter(a -> a.domain().equals(dn)).findFirst().orElse(null);
                if (anchor == null) throw invalid(w.name() + ": domain " + dn + " has no anchor for " + identity.name());
                for (var c : d.capabilities().stream().filter(x -> !x.kind().equals("records")).toList()) {
                    var target = resolveIdentityTarget(d, d.model(c.model()), c.identity(), dn + "." + c.name());
                    if (!target.equals(anchor.model() + "." + anchor.property()))
                        throw invalid(dn + "." + c.name() + ": identity resolves to " + target + ", not the " + identity.name() + " anchor");
                }
            }
            var subjectDomain = f.domain(w.subjectDomain());
            var subject = subjectDomain == null ? null : subjectDomain.capability(w.subjectCapability());
            if (subject == null || !subject.kind().equals("entity")) throw invalid(w.name() + ": subject capability must be an entity capability");
            if (!w.subjectDomain().equals(identity.owner())) throw invalid(w.name() + ": subject domain must own the identity");
            var outputs = new HashSet<String>();
            for (var o : w.outputFields()) {
                if (!outputs.add(o.name())) throw invalid(w.name() + ": duplicate output field " + o.name());
                if (o.from().equals("identity")) continue;
                var parts = o.from().split("\\.");
                var d = parts.length == 3 ? f.domain(parts[0]) : null;
                var c = d == null ? null : d.capability(parts[1]);
                if (c == null || c.kind().equals("records") || !w.domains().contains(parts[0]) || c.measures().stream().noneMatch(m -> m.name().equals(parts[2])))
                    throw invalid(w.name() + ": output " + o.name() + " source " + o.from() + " does not resolve");
            }
            if (w.maxSteps() < 2 || w.maxSteps() > 32) throw invalid(w.name() + ": maxSteps must be in [2,32]");
        }
    }

    /** Resolves 'Property' or 'relationship.Property' to 'Model.Property'. */
    static String resolveIdentityTarget(Domain d, Model model, String path, String where) {
        var parts = path.split("\\.");
        if (parts.length == 1 && model.property(parts[0]) != null) return model.name() + "." + parts[0];
        if (parts.length == 2) {
            var rel = model.relationship(parts[0]);
            var target = rel == null ? null : d.model(rel.target());
            if (target != null && "one".equals(rel.cardinality()) && target.property(parts[1]) != null) return target.name() + "." + parts[1];
        }
        throw invalid(where + ": identity path '" + path + "' does not resolve");
    }

    /** Grounding view of one domain, in the shared intent-domain-metadata contract. Text is normalized for lexical matching. */
    public static IntentDomainMetadata.Document metadata(Domain d) {
        var models = new ArrayList<IntentDomainMetadata.Model>();
        for (var m : d.models())
            models.add(new IntentDomainMetadata.Model(m.name(), m.version(), Lexicon.normalize(m.description()), alias(m.aliases()),
                    m.properties().stream().map(p -> new IntentDomainMetadata.Field(p.name(), p.type(), true, List.<IntentDomainMetadata.Alias>of())).toList(),
                    m.relationships().stream().map(r -> new IntentDomainMetadata.Relationship(r.name(), r.target(), r.cardinality(), List.<IntentDomainMetadata.Alias>of())).toList(),
                    List.of("memory")));
        var services = new ArrayList<IntentDomainMetadata.Service>();
        var subworkflows = new ArrayList<IntentDomainMetadata.Subworkflow>();
        for (var c : d.capabilities().stream().filter(x -> !x.kind().equals("records")).toList()) {
            var caps = List.of(d.name() + "." + c.name());
            var model = d.model(c.model());
            services.add(new IntentDomainMetadata.Service(c.name(), c.version(), Lexicon.normalize(c.description()), alias(c.aliases()),
                    c.intentExamples().stream().map(Lexicon::normalize).toList(), caps, null, null,
                    new IntentDomainMetadata.ServiceImplementation("workflow", c.name() + "Workflow"), c.requiredClaims()));
            subworkflows.add(new IntentDomainMetadata.Subworkflow(c.name() + "Workflow", c.version(), "", List.of(), List.of(),
                    List.of(new IntentDomainMetadata.SubworkflowModelReference(d.name(), model.name(), model.version(), "read")),
                    caps, List.of(c.name()), c.requiredClaims()));
        }
        var doc = new IntentDomainMetadata.Document(IntentDomainMetadata.SCHEMA, d.name(), d.version(), d.fingerprint(),
                List.copyOf(models), List.of(), List.copyOf(services), List.of(), List.copyOf(subworkflows));
        IntentDomainMetadata.validate(doc);
        return doc;
    }

    private static List<IntentDomainMetadata.Alias> alias(List<Alias> aliases) {
        return aliases.stream().map(a -> new IntentDomainMetadata.Alias(Lexicon.normalize(a.value()), a.weight(),
                (int) Math.round(a.weight() * 100))).toList();
    }

    /** SHA-256 over the vocabulary and model files with LF line endings; data rows are provider state, not metadata. */
    public static String fingerprint(String domainYaml, String modelYaml) {
        try {
            var bytes = (domainYaml.replace("\r\n", "\n") + "\n---\n" + modelYaml.replace("\r\n", "\n")).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    // ---- small typed accessors over the parsed YAML tree ----
    static String text(Path p) {
        try {
            var content = Files.readString(p, StandardCharsets.UTF_8);
            return content.startsWith("\uFEFF") ? content.substring(1) : content; // Windows editors add a BOM; it is not content or fingerprint input
        }
        catch (IOException e) { throw invalid("cannot read " + p + ": " + e.getMessage()); }
    }
    static Object read(Path p) { return Yaml.parse(text(p)); }
    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o, String what) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw invalid(what + " must be a mapping");
    }
    static List<Map<String, Object>> maps(Object o, String what) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> list)) throw invalid(what + " must be a sequence");
        var result = new ArrayList<Map<String, Object>>();
        for (var item : list) result.add(map(item, what + " item"));
        return result;
    }
    static List<String> strings(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> list)) throw invalid("expected a sequence of strings");
        return list.stream().map(x -> { if (!(x instanceof String s)) throw invalid("expected a string"); return s; }).toList();
    }
    static String str(Map<String, Object> m, String key) {
        var v = m.get(key);
        if (v == null) return null;
        if (!(v instanceof String s)) throw invalid("'" + key + "' must be a scalar");
        return s;
    }
    static String req(Map<String, Object> m, String key) {
        var v = str(m, key);
        if (v == null || v.isBlank()) throw invalid("'" + key + "' is required");
        return v;
    }
    static List<Alias> aliases(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> list)) throw invalid("aliases must be a sequence");
        var result = new ArrayList<Alias>();
        for (var a : list) {
            if (a instanceof String s) result.add(new Alias(s, 1.0));
            else {
                var m = map(a, "alias");
                double w = Double.parseDouble(req(m, "weight"));
                if (!(w >= 0 && w <= 1)) throw invalid("alias weight must be in [0,1]");
                result.add(new Alias(req(m, "value"), w));
            }
        }
        return List.copyOf(result);
    }
    static IllegalArgumentException invalid(String message) { return new IllegalArgumentException("Federation definition: " + message); }
}
