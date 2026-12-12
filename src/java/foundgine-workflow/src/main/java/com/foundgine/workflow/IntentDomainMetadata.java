package com.foundgine.workflow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.net.URI;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Shared domain metadata endpoint contract and deterministic workflow-level lexical grounding. */
public final class IntentDomainMetadata {
    public static final String SCHEMA = "foundgine.intent-domain-metadata.v1";
    public static final String ENDPOINT = "/.well-known/foundgine/domain-metadata";
    private static final Pattern TOKENS = Pattern.compile("[a-z0-9]+");

    private IntentDomainMetadata() {}

    /** Alias weight is normalized to [0,1] and is lexical evidence, never an authorization grant. */
    public record Alias(String value, double weight, int weightPercent) {}
    public record Field(String name, String type, boolean semantic, List<Alias> aliases) {}
    public record EvidenceField(String name, String type, Boolean required, Boolean nullable, Map<String, Object> validation, String description) {}
    public record Evidence(String name, String version, String description, List<EvidenceField> fields) {}
    public record Relationship(String name, String target, String cardinality, List<Alias> aliases) {}
    public record Model(String name, String version, String description, List<Alias> aliases,
                        List<Field> fields, List<Relationship> relationships, List<String> integrations) {}
    public record EvidenceReference(String name, String version) {}
    public record ServiceImplementation(String type, String workflow) {}
    public record Service(String name, String version, String description, List<Alias> aliases,
                          List<String> intentExamples, List<String> capabilities,
                          EvidenceReference input, EvidenceReference output, ServiceImplementation implementation,
                          List<String> requiredClaims) {}
    public record SubworkflowModelReference(String domain, String name, String version, String step) {}
    public record Subworkflow(String name, String version, String description, List<Alias> aliases,
                              List<String> intentExamples, List<SubworkflowModelReference> models,
                              List<String> capabilities, List<String> services, List<String> requiredClaims) {}
    public record Mutation(String integration, String model, String modelVersion, List<String> capabilities) {}
    public record Document(String schema, String domain, String metadataVersion, String fingerprint, List<Model> models,
                           List<Mutation> mutations, List<Service> services, List<Evidence> evidence, List<Subworkflow> subworkflows) {
        public String endpoint() { return ENDPOINT; }
    }
    /** Convert the immutable metadata document to the language-neutral JSON object shape used by lightweight hosts. */
    public static Map<String, Object> toMap(Document document) {
        validate(document);
        var result = new TreeMap<String, Object>();
        result.put("schema", document.schema());
        result.put("domain", document.domain());
        result.put("metadataVersion", document.metadataVersion());
        result.put("fingerprint", document.fingerprint());
        result.put("models", document.models().stream().map(model -> Map.<String, Object>of(
                "name", model.name(), "version", model.version(), "description", model.description(),
                "aliases", model.aliases().stream().map(IntentDomainMetadata::aliasMap).toList(),
                "fields", model.fields().stream().map(field -> Map.<String, Object>of("name", field.name(), "type", field.type(),
                        "semantic", field.semantic(), "aliases", field.aliases().stream().map(IntentDomainMetadata::aliasMap).toList())).toList(),
                "relationships", model.relationships().stream().map(rel -> Map.<String, Object>of("name", rel.name(), "target", rel.target(),
                        "cardinality", rel.cardinality(), "aliases", rel.aliases().stream().map(IntentDomainMetadata::aliasMap).toList())).toList(),
                "integrations", model.integrations())).toList());
        result.put("mutations", document.mutations().stream().map(mutation -> Map.<String, Object>of("integration", mutation.integration(),
                "model", mutation.model(), "modelVersion", mutation.modelVersion(), "capabilities", mutation.capabilities())).toList());
        result.put("services", document.services().stream().map(service -> {
            var value = new TreeMap<String, Object>();
            value.put("name", service.name()); value.put("version", service.version()); value.put("description", service.description());
            value.put("aliases", service.aliases().stream().map(IntentDomainMetadata::aliasMap).toList());
            value.put("intentExamples", service.intentExamples()); value.put("capabilities", service.capabilities());
            if (service.input() != null) value.put("input", Map.of("name", service.input().name(), "version", service.input().version()));
            if (service.output() != null) value.put("output", Map.of("name", service.output().name(), "version", service.output().version()));
            value.put("implementation", Map.of("type", service.implementation().type(), "workflow", service.implementation().workflow()));
            value.put("requiredClaims", service.requiredClaims());
            return value;
        }).toList());
        result.put("evidence", document.evidence().stream().map(evidence -> {
            var value = new TreeMap<String, Object>(); value.put("name", evidence.name()); value.put("version", evidence.version());
            if (evidence.description() != null) value.put("description", evidence.description());
            value.put("fields", evidence.fields().stream().map(field -> {
                var item = new TreeMap<String, Object>(); item.put("name", field.name()); item.put("type", field.type());
                if (field.required() != null) item.put("required", field.required());
                if (field.nullable() != null) item.put("nullable", field.nullable());
                if (field.validation() != null) item.put("validation", field.validation());
                if (field.description() != null) item.put("description", field.description());
                return item;
            }).toList());
            return value;
        }).toList());
        result.put("subworkflows", document.subworkflows().stream().map(workflow -> Map.<String, Object>of(
                "name", workflow.name(), "version", workflow.version(), "description", workflow.description(),
                "aliases", workflow.aliases().stream().map(IntentDomainMetadata::aliasMap).toList(),
                "intentExamples", workflow.intentExamples(), "models", workflow.models().stream().map(model -> Map.<String, Object>of(
                        "domain", model.domain(), "name", model.name(), "version", model.version(), "step", model.step())).toList(),
                "capabilities", workflow.capabilities(), "services", workflow.services(), "requiredClaims", workflow.requiredClaims())).toList());
        return result;
    }

    private static Map<String, Object> aliasMap(Alias alias) {
        return Map.of("value", alias.value(), "weight", alias.weight(), "weightPercent", alias.weightPercent());
    }

    /** Validate the immutable metadata envelope before it enters grounding or plan compilation. */
    public static void validate(Document document) {
        if (document == null || !SCHEMA.equals(document.schema()) || document.domain() == null || document.domain().isBlank()
                || document.metadataVersion() == null || document.metadataVersion().isBlank()
                || document.fingerprint() == null || !document.fingerprint().matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("Invalid intent domain metadata document.");
        var aliases = new ArrayList<Alias>();
        document.models().forEach(m -> { aliases.addAll(m.aliases()); m.fields().forEach(f -> aliases.addAll(f.aliases()));
            m.relationships().forEach(r -> aliases.addAll(r.aliases())); });
        document.services().forEach(s -> aliases.addAll(s.aliases()));
        document.subworkflows().forEach(s -> aliases.addAll(s.aliases()));
        for (var alias : aliases) if (alias == null || alias.value() == null || alias.value().isBlank()
                || !Double.isFinite(alias.weight()) || alias.weight() < 0 || alias.weight() > 1)
            throw new IllegalArgumentException("Metadata aliases require a non-empty value and a weight in [0,1].");
    }

    /** Implemented by a host/Temporal discovery activity; never call from replay-sensitive workflow code. */
    @FunctionalInterface public interface Client { Document fetch(URI domainApiBaseAddress); }

    public record ContractReference(String name, String version) {}
    public record MetadataReference(String fingerprint, String metadataVersion, String endpoint) {}
    public record ActivityContracts(List<ContractReference> models, List<ContractReference> services,
                                    List<ContractReference> subworkflows) {}
    public record ActivityEnvelope(String schema, String integration, String domain, MetadataReference domainMetadata,
                                   ActivityContracts contracts, Object result, ContractReference evidence) {}
    public static ActivityEnvelope activityEnvelope(String integration, Document metadata,
            List<ContractReference> models, List<ContractReference> services,
            List<ContractReference> subworkflows, Object result, ContractReference evidence) {
        if (integration == null || integration.isBlank() || metadata == null || result == null)
            throw new IllegalArgumentException("integration, metadata and result are required");
        if (metadata.fingerprint() == null || !metadata.fingerprint().matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("Domain metadata must carry a SHA-256 fingerprint");
        ensureReferences(models, metadata.models().stream().map(x -> x.name() + "@" + x.version()).toList(), "model");
        ensureReferences(services, metadata.services().stream().map(x -> x.name() + "@" + x.version()).toList(), "service");
        ensureReferences(subworkflows, metadata.subworkflows().stream().map(x -> x.name() + "@" + x.version()).toList(), "subworkflow");
        if (evidence != null) ensureReferences(List.of(evidence), metadata.evidence().stream().map(x -> x.name() + "@" + x.version()).toList(), "Evidence");
        return new ActivityEnvelope("foundgine.activity-metadata-envelope.v1", integration, metadata.domain(),
                new MetadataReference(metadata.fingerprint(), metadata.metadataVersion(), ENDPOINT),
                new ActivityContracts(List.copyOf(models), List.copyOf(services), List.copyOf(subworkflows)), result, evidence);
    }

    public static void validateActivityEnvelope(ActivityEnvelope envelope, Document metadata, String expectedIntegration) {
        if (envelope == null || metadata == null || envelope.domainMetadata() == null || envelope.contracts() == null
                || envelope.result() == null || !"foundgine.activity-metadata-envelope.v1".equals(envelope.schema())
                || !expectedIntegration.equals(envelope.integration()) || !metadata.domain().equalsIgnoreCase(envelope.domain())
                || !metadata.fingerprint().equalsIgnoreCase(envelope.domainMetadata().fingerprint())
                || !metadata.metadataVersion().equals(envelope.domainMetadata().metadataVersion()))
            throw new IllegalArgumentException("Activity metadata envelope does not match the pinned domain metadata snapshot");
        ensureReferences(envelope.contracts().models(), metadata.models().stream().map(x -> x.name() + "@" + x.version()).toList(), "model");
        ensureReferences(envelope.contracts().services(), metadata.services().stream().map(x -> x.name() + "@" + x.version()).toList(), "service");
        ensureReferences(envelope.contracts().subworkflows(), metadata.subworkflows().stream().map(x -> x.name() + "@" + x.version()).toList(), "subworkflow");
        if (envelope.evidence() != null)
            ensureReferences(List.of(envelope.evidence()), metadata.evidence().stream().map(x -> x.name() + "@" + x.version()).toList(), "Evidence");
    }

    private static void ensureReferences(List<ContractReference> refs, List<String> known, String kind) {
        for (var ref : refs) if (!known.contains(ref.name() + "@" + ref.version()))
            throw new IllegalArgumentException("Unknown " + kind + " contract " + ref.name() + "@" + ref.version());
    }

    public record Candidate(String domain, String kind, String name, String version, double score,
                            Map<String, Double> evidence, List<String> capabilities) {}
    public record Requirement(String requirement, String status, double confidence, double margin,
                              List<Candidate> candidates) {}
    public record Result(List<Requirement> requirements) {
        public boolean complete() { return !requirements.isEmpty() && requirements.stream().allMatch(x -> x.status().equals("candidate")); }
    }

    /** Rank domain capabilities for interpreted requirements; this never dispatches or authorizes execution. */
    public static Result ground(List<String> requirements, List<Document> domains,
                                double minimumScore, double minimumMargin, int topK) {
        if (requirements == null || domains == null) throw new IllegalArgumentException("requirements and domains are required");
        if (minimumScore < 0 || minimumScore > 1 || minimumMargin < 0 || minimumMargin > 1 || topK < 1)
            throw new IllegalArgumentException("thresholds must be in [0,1] and topK must be positive");
        var results = new ArrayList<Requirement>();
        for (var requirement : requirements) {
            var ranked = new ArrayList<Candidate>();
            for (var domain : domains) {
                for (var service : domain.services()) ranked.add(score(requirement, domain.domain(), "service", service.name(),
                        service.version(), service.description(), service.aliases(), service.intentExamples(), service.capabilities(), List.of(), List.of()));
                for (var subworkflow : domain.subworkflows()) ranked.add(score(requirement, domain.domain(), "subworkflow", subworkflow.name(),
                        subworkflow.version(), subworkflow.description(), subworkflow.aliases(), subworkflow.intentExamples(), subworkflow.capabilities(), List.of(), List.of()));
                for (var model : domain.models()) ranked.add(score(requirement, domain.domain(), "model", model.name(),
                        model.version(), model.description(), model.aliases(), List.of(), List.of(),
                        model.fields().stream().flatMap(x -> x.aliases().stream()).toList(),
                        model.relationships().stream().flatMap(x -> x.aliases().stream()).toList()));
            }
            ranked.removeIf(candidate -> candidate.score() <= 0);
            ranked.sort(Comparator.comparingDouble(Candidate::score).reversed()
                    .thenComparing(Candidate::domain).thenComparing(Candidate::kind)
                    .thenComparing(Candidate::name).thenComparing(Candidate::version));
            var selected = List.copyOf(ranked.subList(0, Math.min(topK, ranked.size())));
            double confidence = selected.isEmpty() ? 0 : selected.get(0).score();
            double margin = selected.size() > 1 ? confidence - selected.get(1).score() : confidence;
            String status = confidence < minimumScore ? "unmatched" : margin < minimumMargin ? "ambiguous" : "candidate";
            results.add(new Requirement(requirement, status, confidence, margin, selected));
        }
        return new Result(List.copyOf(results));
    }

    public static Result ground(List<String> requirements, List<Document> domains) {
        return ground(requirements, domains, 0.20, 0.05, 5);
    }

    private static Candidate score(String query, String domain, String kind, String name, String version,
                                   String description, List<Alias> aliases, List<String> examples, List<String> capabilities,
                                   List<Alias> fieldAliases, List<Alias> relationshipAliases) {
        double alias = aliases.stream().mapToDouble(a -> a.weight() * similarity(query, a.value())).max().orElse(0);
        double fieldAlias = fieldAliases.stream().mapToDouble(a -> a.weight() * similarity(query, a.value())).max().orElse(0);
        double relationshipAlias = relationshipAliases.stream().mapToDouble(a -> a.weight() * similarity(query, a.value())).max().orElse(0);
        double example = examples.stream().mapToDouble(x -> similarity(query, x)).max().orElse(0);
        double desc = similarity(query, description);
        double nameScore = similarity(query, name);
        double score = Math.round((0.40 * alias + 0.15 * example + 0.10 * desc + 0.10 * nameScore
                + 0.15 * fieldAlias + 0.10 * relationshipAlias) * 1_000_000d) / 1_000_000d;
        var evidence = new TreeMap<String, Double>();
        evidence.put("alias", round(alias)); evidence.put("intentExample", round(example));
        evidence.put("description", round(desc)); evidence.put("name", round(nameScore));
        evidence.put("fieldAlias", round(fieldAlias)); evidence.put("relationshipAlias", round(relationshipAlias));
        return new Candidate(domain, kind, name, version, score, Map.copyOf(evidence), capabilities);
    }

    private static double round(double value) { return Math.round(value * 1_000_000d) / 1_000_000d; }

    private static double similarity(String left, String right) {
        if (left == null || right == null || left.isBlank() || right.isBlank()) return 0;
        if (left.trim().equalsIgnoreCase(right.trim())) return 1;
        Set<String> a = tokens(left), b = tokens(right);
        if (a.isEmpty() || b.isEmpty()) return 0;
        var intersection = new HashSet<>(a); intersection.retainAll(b);
        var union = new HashSet<>(a); union.addAll(b);
        return (double) intersection.size() / union.size();
    }

    private static Set<String> tokens(String value) {
        var matcher = TOKENS.matcher(value.toLowerCase());
        var result = new HashSet<String>();
        while (matcher.find()) if (matcher.group().length() > 1) result.add(matcher.group());
        return result;
    }
}
