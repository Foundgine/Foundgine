package com.foundgine.federation;

import com.foundgine.workflow.IntentComposition;
import com.foundgine.workflow.IntentDomainMetadata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns one natural-language intent into a federated plan:
 * subject resolution through the integration contract, per-requirement grounding against the available domains'
 * published vocabulary, then compilation with the shared IntentComposition planner. It never authorizes or executes.
 */
public final class Planner {
    private Planner() {}

    public static final double MINIMUM_SCORE = 0.20;
    public static final double MINIMUM_MARGIN = 0.05;
    /** A requirement that splits into two parts, each grounding this strongly to a different capability, hides a dropped condition. */
    public static final double SPLIT_MINIMUM_SCORE = 0.35;
    static final int SPLIT_MINIMUM_TOKENS = 2;

    public record Step(String id, String domain, String capability, String version, String requirement,
                       List<String> dependsOn, List<String> requiredClaims, String metadataFingerprint) {}
    public record Option(String domain, String capability, String description, double score) {}
    public record Clarification(String requirementId, String text, List<Option> options) {}
    public record Result(String status, String message, String intentFingerprint, String workflow,
                         List<Step> steps, List<Clarification> clarifications) {
        public boolean planned() { return status.equals("PLANNED"); }
    }

    public static Result plan(Definitions.Federation f, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w, String intent, Set<String> availableDomains) {
        if (intent == null || intent.isBlank() || intent.length() > 2000) throw new IllegalArgumentException("intent must be 1-2000 characters");
        var fingerprint = sha256(intent);
        var negation = Lexicon.negation(intent);
        if (negation != null)
            return outcome("UNSUPPORTED", "Negated conditions are not supported ('" + negation + "').", fingerprint, w, List.of());
        var segments = Lexicon.segment(intent);
        if (segments.disjunctive())
            return outcome("NEEDS_CLARIFICATION", "Only conjunctive requests ('and') are supported; restate the alternatives as separate requests.", fingerprint, w, List.of());
        if (segments.clauses().isEmpty()) return outcome("UNSUPPORTED", "No subject was found in the request.", fingerprint, w, List.of());

        var domains = w.domains().stream().filter(availableDomains::contains).map(f::domain).toList();
        var identity = f.identity(w.subjectIdentity());
        if (!availableDomains.contains(w.subjectDomain()))
            return outcome("UNSUPPORTED", "The " + identity.name() + " owner domain '" + w.subjectDomain() + "' is not available.", fingerprint, w, List.of());

        // 1. Subject: longest leading phrase of the first clause that names a model anchored to the workflow identity.
        var first = segments.clauses().get(0);
        int subjectLength = 0;
        var subjectIdentities = new LinkedHashSet<String>();
        var nonIdentityMatch = false;
        var subjectModels = new java.util.HashSet<String>();
        for (int k = Math.min(3, first.size()); k >= 1 && subjectLength == 0; k--) {
            var phrase = Lexicon.normalize(String.join(" ", first.subList(0, k).stream().map(Lexicon.Token::raw).toList()));
            // A trailing stop word belongs to the condition: "customers at risk" is the subject "customers" and "at risk".
            if (phrase.isEmpty() || Lexicon.normalize(first.get(k - 1).raw()).isEmpty()) continue;
            for (var d : domains) for (var m : d.models()) {
                boolean named = Lexicon.normalize(m.name()).equals(phrase)
                        || m.aliases().stream().anyMatch(a -> Lexicon.normalize(a.value()).equals(phrase));
                if (!named) continue;
                subjectLength = k;
                var anchored = f.identities().stream().filter(i -> {
                    var a = i.anchors().stream().filter(anchor -> anchor.domain().equals(d.name())).findFirst().orElse(null);
                    return a != null && a.model().equals(m.name()) && a.version().equals(m.version());
                }).map(com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedIdentity::name).toList();
                subjectModels.add(d.name() + "." + m.name());
                if (anchored.isEmpty()) nonIdentityMatch = true; else subjectIdentities.addAll(anchored);
            }
        }
        if (subjectLength == 0)
            return outcome("UNSUPPORTED", "The request does not name a " + identity.name() + " in any available domain vocabulary.", fingerprint, w, List.of());
        if (subjectIdentities.size() > 1)
            return outcome("NEEDS_CLARIFICATION", "The subject names more than one shared identity: " + subjectIdentities + ".", fingerprint, w, List.of());
        if (subjectIdentities.isEmpty() || !subjectIdentities.contains(w.subjectIdentity()))
            return outcome("UNSUPPORTED", "Workflow '" + w.name() + "' answers questions about " + identity.name()
                    + (nonIdentityMatch ? "; the subject is a domain record, not the shared identity." : "."), fingerprint, w, List.of());

        // 2. Untrusted proposal with exact source spans, validated by the shared composer contract.
        var requirements = new ArrayList<IntentComposition.Requirement>();
        requirements.add(Lexicon.requirement("subject", intent, first.subList(0, subjectLength), List.of()));
        var filterClauses = new ArrayList<List<Lexicon.Token>>();
        if (first.size() > subjectLength) filterClauses.add(first.subList(subjectLength, first.size()));
        filterClauses.addAll(segments.clauses().subList(1, segments.clauses().size()));
        for (int i = 0; i < filterClauses.size(); i++)
            requirements.add(Lexicon.requirement("r" + (i + 1), intent, filterClauses.get(i), List.of("subject")));
        IntentComposition.validate(new IntentComposition.Proposal(intent, requirements));
        var filters = requirements.subList(1, requirements.size());
        if (filters.size() + 1 > w.maxSteps())
            return outcome("UNSUPPORTED", "The request needs more than " + w.maxSteps() + " steps.", fingerprint, w, List.of());

        var subject = String.join(" ", first.subList(0, subjectLength).stream().map(Lexicon.Token::raw).toList());
        var ambiguousSubject = Coverage.isAmbiguousSubject(subject, domains)
                ? outcome("NEEDS_CLARIFICATION", "'" + subject + "' names more than one kind of record; say which you mean.", fingerprint, w, List.of())
                : null;

        var owner = f.domain(w.subjectDomain());
        var subjectCapability = owner.capability(w.subjectCapability());
        var steps = new ArrayList<Step>();
        steps.add(new Step("subject", owner.name(), subjectCapability.name(), subjectCapability.version(), requirements.get(0).text(),
                List.of(), subjectCapability.requiredClaims(), owner.fingerprint()));
        if (filters.isEmpty()) return ambiguousSubject != null ? ambiguousSubject
                : new Result("PLANNED", "Subject only.", fingerprint, w.name(), List.copyOf(steps), List.of());

        // 3. Grounding against each available domain's own published vocabulary.
        var documents = domains.stream().map(Definitions::metadata).toList();
        var normalized = filters.stream().map(r -> Lexicon.normalize(r.text())).toList();
        var grounding = IntentDomainMetadata.ground(normalized, documents, MINIMUM_SCORE, 0, 20);
        var clarifications = new ArrayList<Clarification>();
        var unsupported = new ArrayList<String>();
        var matches = new ArrayList<IntentDomainMetadata.Candidate>();
        for (int i = 0; i < filters.size(); i++) {
            var services = grounding.requirements().get(i).candidates().stream().filter(c -> c.kind().equals("service"))
                    .sorted(Comparator.comparingDouble(IntentDomainMetadata.Candidate::score).reversed()
                            .thenComparing(IntentDomainMetadata.Candidate::domain).thenComparing(IntentDomainMetadata.Candidate::name)).toList();
            if (services.isEmpty() || services.get(0).score() < MINIMUM_SCORE) { unsupported.add("'" + filters.get(i).text() + "'"); continue; }
            matches.add(services.get(0));
            double top = services.get(0).score();
            var close = services.stream().filter(c -> top - c.score() < MINIMUM_MARGIN).toList();
            if (close.size() > 1)
                clarifications.add(new Clarification(filters.get(i).id(), filters.get(i).text(), close.stream().map(c -> new Option(c.domain(), c.name(),
                        f.domain(c.domain()).capability(c.name()).description(), c.score())).toList()));
        }
        if (!unsupported.isEmpty())
            return outcome("UNSUPPORTED", "No available domain publishes a capability for " + String.join(", ", unsupported) + ".", fingerprint, w, List.of());
        if (!clarifications.isEmpty())
            return outcome("NEEDS_CLARIFICATION", "Some requirements match more than one domain capability.", fingerprint, w, clarifications);

        // 3b. A clause without a separator ("overdue invoices open support issues") grounds to one capability and the other
        // condition would be dropped silently, so a clause that splits into two strong, different capabilities is rejected.
        for (int i = 0; i < filters.size(); i++) {
            if (hidesSecondCondition(normalized.get(i), documents))
                return outcome("NEEDS_CLARIFICATION", "'" + filters.get(i).text() + "' appears to contain more than one condition; separate them with 'and'.",
                        fingerprint, w, List.of());
        }

        // 3c. Grounding scores partial matches, so the words it did not match, or a qualifier the request never said, would
        // be lost. Every word must belong to the matched capability's vocabulary, and a bare fragment of a phrase is ambiguous.
        for (int i = 0; i < filters.size(); i++) {
            var domain = f.domain(matches.get(i).domain());
            var capability = domain.capability(matches.get(i).name());
            var unknown = Coverage.unknownWord(normalized.get(i), domain, capability);
            if (unknown != null)
                return outcome("UNSUPPORTED", "No available domain publishes a capability for '" + filters.get(i).text() + "' ('" + unknown + "' is not covered).",
                        fingerprint, w, List.of());
            if (Coverage.isFragment(filters.get(i).text(), domain, capability))
                return outcome("NEEDS_CLARIFICATION", "'" + filters.get(i).text() + "' is only part of what '" + capability.name() + "' answers; say which you mean.",
                        fingerprint, w, List.of());
            // "purchase orders": both halves name one record, so this is a compound nobody published, not a condition on it.
            if (subjectModels.contains(domain.name() + "." + capability.model()) && !Coverage.hasWholePhrase(filters.get(i).text(), capability))
                return outcome("UNSUPPORTED", "No available domain publishes a capability for '" + subject + " " + filters.get(i).text() + "'.", fingerprint, w, List.of());
        }

        if (ambiguousSubject != null) return ambiguousSubject;

        // 4. Compile with the shared composer over the normalized grounding view (spans point into that view).
        var view = new StringBuilder();
        var viewRequirements = new ArrayList<IntentComposition.Requirement>();
        for (int i = 0; i < filters.size(); i++) {
            if (i > 0) view.append(" | ");
            int start = view.length();
            view.append(normalized.get(i));
            viewRequirements.add(new IntentComposition.Requirement(filters.get(i).id(), normalized.get(i), start, view.length(), List.of()));
        }
        var composed = IntentComposition.compose(new IntentComposition.Proposal(view.toString(), viewRequirements), documents,
                MINIMUM_SCORE, MINIMUM_MARGIN);
        if (!composed.executable()) return outcome(composed.status(), composed.message(), fingerprint, w, List.of());
        var seen = new LinkedHashSet<String>();
        for (var s : composed.plan().steps()) {
            var capability = s.businessService();
            if (!seen.add(s.domain() + "." + capability)) continue; // two phrasings of the same capability run once
            var text = filters.stream().filter(r -> r.id().equals(s.id())).findFirst().orElseThrow().text();
            steps.add(new Step(s.id(), s.domain(), capability, s.version(), text, List.of("subject"), s.requiredClaims(), s.metadataFingerprint()));
        }
        return new Result("PLANNED", "Every requirement grounds to exactly one domain capability.", fingerprint, w.name(), List.copyOf(steps), List.of());
    }

    private static boolean hidesSecondCondition(String normalized, List<IntentDomainMetadata.Document> documents) {
        var tokens = normalized.isEmpty() ? new String[0] : normalized.split(" ");
        if (tokens.length < 2 * SPLIT_MINIMUM_TOKENS) return false;
        var parts = new ArrayList<String>();
        for (int k = SPLIT_MINIMUM_TOKENS; k <= tokens.length - SPLIT_MINIMUM_TOKENS; k++) {
            parts.add(String.join(" ", java.util.Arrays.copyOfRange(tokens, 0, k)));
            parts.add(String.join(" ", java.util.Arrays.copyOfRange(tokens, k, tokens.length)));
        }
        var grounding = IntentDomainMetadata.ground(parts, documents, 0, 0, 20);
        for (int k = 0; k < parts.size(); k += 2) {
            var left = topService(grounding.requirements().get(k).candidates());
            var right = topService(grounding.requirements().get(k + 1).candidates());
            if (left != null && right != null && left.score() >= SPLIT_MINIMUM_SCORE && right.score() >= SPLIT_MINIMUM_SCORE
                    && !(left.domain().equals(right.domain()) && left.name().equals(right.name()))) return true;
        }
        return false;
    }

    private static IntentDomainMetadata.Candidate topService(List<IntentDomainMetadata.Candidate> candidates) {
        return candidates.stream().filter(c -> c.kind().equals("service"))
                .min(Comparator.comparingDouble(IntentDomainMetadata.Candidate::score).reversed()
                        .thenComparing(IntentDomainMetadata.Candidate::domain).thenComparing(IntentDomainMetadata.Candidate::name)).orElse(null);
    }

    private static Result outcome(String status, String message, String fingerprint, com.foundgine.runtime.configuration.FoundgineYamlFederationPlan.FederatedWorkflow w, List<Clarification> c) {
        return new Result(status, message, fingerprint, w.name(), List.of(), List.copyOf(c));
    }

    static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
