package com.foundgine.workflow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validates an untrusted intent decomposition and compiles grounded service/subworkflow candidates into a pinned plan. */
public final class IntentComposition {
    private IntentComposition() {}
    public static final int MAX_REQUIREMENTS = 32;

    /** A requirement must point to an exact source span; dependencies are explicit, never guessed by the planner. */
    public record Requirement(String id, String text, int sourceStart, int sourceEnd, List<String> dependsOn) {}
    public record Proposal(String originalIntent, List<Requirement> requirements) {}
    public record MetadataSnapshot(String domain, String metadataVersion, String fingerprint) {}
    public record Step(String id, String domain, String kind, String capability, String version, String businessService,
                       List<String> dependsOn, List<String> capabilities, List<String> requiredClaims,
                       IntentDomainMetadata.EvidenceReference input, IntentDomainMetadata.EvidenceReference output,
                       String metadataFingerprint) {}
    public record Plan(String sourceIntentFingerprint, List<MetadataSnapshot> metadata, List<Step> steps) {}
    public record CompositionResult(String status, String message, Plan plan,
                                    List<IntentDomainMetadata.Requirement> grounding) {
        public boolean executable() { return "COMPILED".equals(status) && plan != null; }
    }

    /** Provider boundary: implementations may use deterministic rules or an AI interpreter inside an Activity. */
    @FunctionalInterface public interface Interpreter { Proposal interpret(String originalIntent); }

    public static Proposal validate(Proposal proposal) {
        if (proposal == null || proposal.originalIntent() == null || proposal.originalIntent().isBlank())
            throw new IllegalArgumentException("Original intent is required.");
        if (proposal.requirements() == null || proposal.requirements().isEmpty() || proposal.requirements().size() > MAX_REQUIREMENTS)
            throw new IllegalArgumentException("Intent decomposition must contain 1 to " + MAX_REQUIREMENTS + " requirements.");
        var ids = new LinkedHashSet<String>();
        for (var r : proposal.requirements()) {
            if (r == null || r.id() == null || !r.id().matches("[a-z][a-z0-9-]{0,31}") || !ids.add(r.id()))
                throw new IllegalArgumentException("Requirement IDs must be unique lowercase identifiers.");
            if (r.text() == null || r.text().isBlank() || r.sourceStart() < 0 || r.sourceEnd() <= r.sourceStart()
                    || r.sourceEnd() > proposal.originalIntent().length()
                    || !proposal.originalIntent().substring(r.sourceStart(), r.sourceEnd()).equals(r.text()))
                throw new IllegalArgumentException("Requirement '" + r.id() + "' must preserve an exact source span.");
            if (r.dependsOn() == null || new HashSet<>(r.dependsOn()).size() != r.dependsOn().size()
                    || r.dependsOn().contains(r.id()))
                throw new IllegalArgumentException("Requirement dependencies must be unique and cannot reference themselves.");
        }
        var spans = proposal.requirements().stream().sorted(Comparator.comparingInt(Requirement::sourceStart)).toList();
        for (int i = 1; i < spans.size(); i++)
            if (spans.get(i).sourceStart() < spans.get(i - 1).sourceEnd())
                throw new IllegalArgumentException("Requirement source spans cannot overlap.");
        for (var r : proposal.requirements()) for (var dependency : r.dependsOn())
            if (!ids.contains(dependency)) throw new IllegalArgumentException("Unknown dependency '" + dependency + "'.");
        topologicalRequirements(proposal.requirements()); // rejects cycles
        return new Proposal(proposal.originalIntent(), List.copyOf(proposal.requirements()));
    }

    /** Compile only executable Service/Subworkflow matches. Model matches are grounding evidence, never dispatch targets. */
    public static CompositionResult compose(Proposal raw, List<IntentDomainMetadata.Document> domains,
                                            double minimumScore, double minimumMargin) {
        var proposal = validate(raw);
        if (domains == null || domains.isEmpty()) return rejected("No domain metadata snapshots were supplied.", List.of());
        domains.forEach(IntentDomainMetadata::validate);
        if (domains.stream().map(IntentDomainMetadata.Document::domain).map(String::toLowerCase).distinct().count() != domains.size())
            throw new IllegalArgumentException("Domain metadata snapshots must have unique domain identities.");
        var grounding = IntentDomainMetadata.ground(proposal.requirements().stream().map(Requirement::text).toList(), domains,
                minimumScore, 0, 20);
        var steps = new ArrayList<Step>();
        for (int i = 0; i < proposal.requirements().size(); i++) {
            var requirement = proposal.requirements().get(i);
            var ranked = grounding.requirements().get(i).candidates().stream()
                    .filter(c -> c.kind().equals("service") || c.kind().equals("subworkflow"))
                    .sorted(Comparator.comparingDouble(IntentDomainMetadata.Candidate::score).reversed()
                            .thenComparing(IntentDomainMetadata.Candidate::domain)
                            .thenComparing(IntentDomainMetadata.Candidate::kind)
                            .thenComparing(IntentDomainMetadata.Candidate::name)).toList();
            if (ranked.isEmpty() || ranked.getFirst().score() < minimumScore)
                return rejected("No executable service or subworkflow grounds requirement '" + requirement.id() + "'.", grounding.requirements());
            var selected = ranked.getFirst();
            var sameKind = ranked.stream().filter(c -> c.kind().equals(selected.kind())).toList();
            double margin = sameKind.size() > 1 ? sameKind.getFirst().score() - sameKind.get(1).score() : sameKind.getFirst().score();
            if (margin < minimumMargin)
                return rejected("Requirement '" + requirement.id() + "' has ambiguous " + selected.kind() + " capabilities.", grounding.requirements());
            var domain = domains.stream().filter(d -> d.domain().equals(selected.domain())).findFirst().orElseThrow();
            String subworkflowName, subworkflowVersion, businessService = null;
            List<String> capabilities, claims;
            IntentDomainMetadata.EvidenceReference input = null, output = null;
            if (selected.kind().equals("service")) {
                var service = domain.services().stream().filter(s -> s.name().equals(selected.name()) && s.version().equals(selected.version())).findFirst().orElse(null);
                if (service == null) return rejected("Selected service is absent from its metadata snapshot.", grounding.requirements());
                var mapped = domain.subworkflows().stream().filter(s -> s.services().contains(service.name())
                        || (service.implementation() != null && "workflow".equalsIgnoreCase(service.implementation().type())
                        && s.name().equals(service.implementation().workflow()))).toList();
                if (mapped.size() != 1) return rejected(mapped.isEmpty()
                        ? "Service '" + service.name() + "' has no published semantic subworkflow."
                        : "Service '" + service.name() + "' maps to multiple subworkflows and needs disambiguation.", grounding.requirements());
                var subworkflow = mapped.getFirst();
                validateSubworkflowModels(subworkflow, domains);
                subworkflowName = subworkflow.name(); subworkflowVersion = subworkflow.version(); businessService = service.name();
                capabilities = java.util.stream.Stream.concat(service.capabilities().stream(), subworkflow.capabilities().stream()).distinct().toList();
                claims = java.util.stream.Stream.concat(service.requiredClaims().stream(), subworkflow.requiredClaims().stream()).distinct().toList();
                input = service.input(); output = service.output();
            } else {
                var subworkflow = domain.subworkflows().stream().filter(s -> s.name().equals(selected.name()) && s.version().equals(selected.version())).findFirst().orElse(null);
                if (subworkflow == null) return rejected("Selected subworkflow is absent from its metadata snapshot.", grounding.requirements());
                validateSubworkflowModels(subworkflow, domains);
                subworkflowName = subworkflow.name(); subworkflowVersion = subworkflow.version();
                capabilities = subworkflow.capabilities(); claims = subworkflow.requiredClaims();
            }
            steps.add(new Step(requirement.id(), selected.domain(), "subworkflow", subworkflowName, subworkflowVersion,
                    businessService, requirement.dependsOn(), capabilities, claims, input, output, domain.fingerprint()));
        }
        var snapshots = domains.stream().sorted(Comparator.comparing(IntentDomainMetadata.Document::domain))
                .map(d -> new MetadataSnapshot(d.domain(), d.metadataVersion(), d.fingerprint())).toList();
        var ordered = topologicalSteps(steps);
        var plan = new Plan(sha256(proposal.originalIntent()), snapshots, ordered);
        return new CompositionResult("COMPILED", "All requirements have unique grounded execution capabilities.", plan, grounding.requirements());
    }

    private static void validateSubworkflowModels(IntentDomainMetadata.Subworkflow subworkflow,
                                                  List<IntentDomainMetadata.Document> domains) {
        for (var reference : subworkflow.models()) {
            var owner = domains.stream().filter(d -> d.domain().equalsIgnoreCase(reference.domain())).findFirst().orElse(null);
            if (owner == null || owner.models().stream().noneMatch(m -> m.name().equals(reference.name()) && m.version().equals(reference.version())))
                throw new IllegalArgumentException("Subworkflow '" + subworkflow.name() + "' references unpublished model '"
                        + reference.domain() + "." + reference.name() + "@" + reference.version() + "'.");
        }
    }

    private static CompositionResult rejected(String message, List<IntentDomainMetadata.Requirement> grounding) {
        return new CompositionResult("NEEDS_CLARIFICATION", message, null, List.copyOf(grounding));
    }

    private static List<Requirement> topologicalRequirements(List<Requirement> source) {
        var byId = new LinkedHashMap<String, Requirement>(); source.forEach(x -> byId.put(x.id(), x));
        var output = new ArrayList<Requirement>(); var done = new HashSet<String>();
        while (output.size() < source.size()) {
            boolean progressed = false;
            for (var r : source) if (!done.contains(r.id()) && done.containsAll(r.dependsOn())) {
                output.add(r); done.add(r.id()); progressed = true;
            }
            if (!progressed) throw new IllegalArgumentException("Requirement dependency graph contains a cycle.");
        }
        return List.copyOf(output);
    }

    private static List<Step> topologicalSteps(List<Step> source) {
        var output = new ArrayList<Step>(); var done = new HashSet<String>();
        while (output.size() < source.size()) {
            boolean progressed = false;
            for (var s : source) if (!done.contains(s.id()) && done.containsAll(s.dependsOn())) {
                output.add(s); done.add(s.id()); progressed = true;
            }
            if (!progressed) throw new IllegalArgumentException("Execution graph contains a dependency cycle.");
        }
        return List.copyOf(output);
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
