using System.Security.Cryptography;
using System.Text;
using Foundgine.Runtime.Configuration;
using Foundgine.Workflow;

namespace Foundgine.Federation;

public sealed record FederatedStep(string Id, string Domain, string Capability, string Version, string Requirement,
    IReadOnlyList<string> DependsOn, IReadOnlyList<string> RequiredClaims, string MetadataFingerprint);
public sealed record FederatedOption(string Domain, string Capability, string? Description, double Score);
public sealed record FederatedClarification(string RequirementId, string Text, IReadOnlyList<FederatedOption> Options);
public sealed record FederatedPlan(string Status, string Message, string IntentFingerprint, string Workflow,
    IReadOnlyList<FederatedStep> Steps, IReadOnlyList<FederatedClarification> Clarifications)
{
    public bool Planned => Status == "PLANNED";
}

/// <summary>
/// Turns one natural-language intent into a federated plan: subject resolution through the integration contract,
/// per-requirement grounding against the available domains' published vocabulary, then compilation with the shared
/// <see cref="WorkflowIntentComposer"/>. It never authorizes or executes. Mirrors the Java <c>Planner</c> class.
/// </summary>
public static class FederatedPlanner
{
    public const double MinimumScore = 0.20;
    public const double MinimumMargin = 0.05;
    /// <summary>A requirement that splits into two parts, each grounding this strongly to a different capability, hides a dropped condition.</summary>
    public const double SplitMinimumScore = 0.35;
    internal const int SplitMinimumTokens = 2;

    public static FederatedPlan Plan(FederationDefinition f, FoundgineYamlFederatedWorkflow w, string intent, IReadOnlySet<string> availableDomains)
    {
        if (string.IsNullOrWhiteSpace(intent) || intent.Length > 2000) throw new ArgumentException("intent must be 1-2000 characters");
        var fingerprint = Sha256(intent);
        if (FederationLexicon.Negation(intent) is { } negation)
            return Outcome("UNSUPPORTED", $"Negated conditions are not supported ('{negation}').", fingerprint, w, []);
        var segments = FederationLexicon.Segment(intent);
        if (segments.Disjunctive)
            return Outcome("NEEDS_CLARIFICATION", "Only conjunctive requests ('and') are supported; restate the alternatives as separate requests.", fingerprint, w, []);
        if (segments.Clauses.Count == 0) return Outcome("UNSUPPORTED", "No subject was found in the request.", fingerprint, w, []);

        var domains = w.Domains.Where(availableDomains.Contains).Select(d => f.Domain(d)!).ToArray();
        var identity = f.Identity(w.SubjectIdentity)!;
        if (!availableDomains.Contains(w.SubjectDomain))
            return Outcome("UNSUPPORTED", $"The {identity.Name} owner domain '{w.SubjectDomain}' is not available.", fingerprint, w, []);

        // 1. Subject: longest leading phrase of the first clause that names a model anchored to the workflow identity.
        var first = segments.Clauses[0];
        var subjectLength = 0;
        var subjectIdentities = new List<string>();
        var nonIdentityMatch = false;
        var subjectModels = new HashSet<string>(StringComparer.Ordinal);
        for (var k = Math.Min(3, first.Count); k >= 1 && subjectLength == 0; k--)
        {
            var phrase = FederationLexicon.Normalize(string.Join(" ", first.Take(k).Select(t => t.Raw)));
            // A trailing stop word belongs to the condition: "customers at risk" is the subject "customers" and "at risk".
            if (phrase.Length == 0 || FederationLexicon.Normalize(first[k - 1].Raw).Length == 0) continue;
            foreach (var d in domains)
            foreach (var m in d.Models)
            {
                var named = FederationLexicon.Normalize(m.Name) == phrase || m.Aliases.Any(a => FederationLexicon.Normalize(a.Value) == phrase);
                if (!named) continue;
                subjectLength = k;
                var anchored = f.Identities.Where(i => i.Anchors.FirstOrDefault(a => a.Domain == d.Name) is { } anchor && anchor.Model == m.Name && anchor.Version == m.Version).Select(i => i.Name).ToArray();
                subjectModels.Add(d.Name + "." + m.Name);
                if (anchored.Length == 0) nonIdentityMatch = true;
                else foreach (var a in anchored) if (!subjectIdentities.Contains(a)) subjectIdentities.Add(a);
            }
        }
        if (subjectLength == 0)
            return Outcome("UNSUPPORTED", $"The request does not name a {identity.Name} in any available domain vocabulary.", fingerprint, w, []);
        if (subjectIdentities.Count > 1)
            return Outcome("NEEDS_CLARIFICATION", $"The subject names more than one shared identity: [{string.Join(", ", subjectIdentities)}].", fingerprint, w, []);
        if (!subjectIdentities.Contains(w.SubjectIdentity))
            return Outcome("UNSUPPORTED", $"Workflow '{w.Name}' answers questions about {identity.Name}"
                + (nonIdentityMatch ? "; the subject is a domain record, not the shared identity." : "."), fingerprint, w, []);

        // 2. Untrusted proposal with exact source spans, validated by the shared composer contract.
        var requirements = new List<WorkflowIntentComposer.Requirement>
        {
            FederationLexicon.Requirement("subject", intent, first.Take(subjectLength).ToArray(), []),
        };
        var filterClauses = new List<IReadOnlyList<FederationLexicon.Token>>();
        if (first.Count > subjectLength) filterClauses.Add(first.Skip(subjectLength).ToArray());
        filterClauses.AddRange(segments.Clauses.Skip(1));
        for (var i = 0; i < filterClauses.Count; i++)
            requirements.Add(FederationLexicon.Requirement("r" + (i + 1), intent, filterClauses[i], ["subject"]));
        WorkflowIntentComposer.Validate(new WorkflowIntentComposer.Proposal(intent, requirements));
        var filters = requirements.Skip(1).ToArray();
        if (filters.Length + 1 > w.MaxSteps)
            return Outcome("UNSUPPORTED", $"The request needs more than {w.MaxSteps} steps.", fingerprint, w, []);

        var subject = string.Join(" ", first.Take(subjectLength).Select(t => t.Raw));
        var ambiguousSubject = FederationCoverage.IsAmbiguousSubject(subject, domains)
            ? Outcome("NEEDS_CLARIFICATION", $"'{subject}' names more than one kind of record; say which you mean.", fingerprint, w, [])
            : null;

        var owner = f.Domain(w.SubjectDomain)!;
        var subjectCapability = owner.Capability(w.SubjectCapability)!;
        var steps = new List<FederatedStep>
        {
            new("subject", owner.Name, subjectCapability.Name, subjectCapability.Version, requirements[0].Text, [],
                subjectCapability.RequiredClaims, owner.Fingerprint),
        };
        if (filters.Length == 0) return ambiguousSubject ?? new FederatedPlan("PLANNED", "Subject only.", fingerprint, w.Name, steps, []);

        // 3. Grounding against each available domain's own published vocabulary.
        var documents = domains.Select(FederationDefinitions.Metadata).ToArray();
        var normalized = filters.Select(r => FederationLexicon.Normalize(r.Text)).ToArray();
        var grounding = WorkflowLexicalGrounder.Ground(normalized, documents, MinimumScore, 0, 20);
        var clarifications = new List<FederatedClarification>();
        var unsupported = new List<string>();
        var matches = new WorkflowIntentCandidate?[filters.Length];
        for (var i = 0; i < filters.Length; i++)
        {
            var services = grounding.Requirements[i].Candidates.Where(c => c.Kind == "service")
                .OrderByDescending(c => c.Score).ThenBy(c => c.Domain, StringComparer.Ordinal).ThenBy(c => c.Name, StringComparer.Ordinal).ToArray();
            if (services.Length == 0 || services[0].Score < MinimumScore) { unsupported.Add($"'{filters[i].Text}'"); continue; }
            matches[i] = services[0];
            var top = services[0].Score;
            var close = services.Where(c => top - c.Score < MinimumMargin).ToArray();
            if (close.Length > 1)
                clarifications.Add(new FederatedClarification(filters[i].Id, filters[i].Text, close.Select(c =>
                    new FederatedOption(c.Domain, c.Name, f.Domain(c.Domain)!.Capability(c.Name)!.Description, c.Score)).ToArray()));
        }
        if (unsupported.Count > 0)
            return Outcome("UNSUPPORTED", $"No available domain publishes a capability for {string.Join(", ", unsupported)}.", fingerprint, w, []);
        if (clarifications.Count > 0)
            return Outcome("NEEDS_CLARIFICATION", "Some requirements match more than one domain capability.", fingerprint, w, clarifications);

        // 3b. A clause without a separator ("overdue invoices open support issues") grounds to one capability and the other
        // condition would be dropped silently, so a clause that splits into two strong, different capabilities is rejected.
        for (var i = 0; i < filters.Length; i++)
            if (HidesSecondCondition(normalized[i], documents))
                return Outcome("NEEDS_CLARIFICATION", $"'{filters[i].Text}' appears to contain more than one condition; separate them with 'and'.",
                    fingerprint, w, []);

        // 3c. Grounding scores partial matches, so the words it did not match, or a qualifier the request never said, would
        // be lost. Every word must belong to the matched capability's vocabulary, and a bare fragment of a phrase is ambiguous.
        for (var i = 0; i < filters.Length; i++)
        {
            var domain = f.Domain(matches[i]!.Domain)!;
            var capability = domain.Capability(matches[i]!.Name)!;
            if (FederationCoverage.UnknownWord(normalized[i], domain, capability) is { } unknown)
                return Outcome("UNSUPPORTED", $"No available domain publishes a capability for '{filters[i].Text}' ('{unknown}' is not covered).",
                    fingerprint, w, []);
            if (FederationCoverage.IsFragment(filters[i].Text, domain, capability))
                return Outcome("NEEDS_CLARIFICATION", $"'{filters[i].Text}' is only part of what '{capability.Name}' answers; say which you mean.",
                    fingerprint, w, []);
            // "purchase orders": both halves name one record, so this is a compound nobody published, not a condition on it.
            if (subjectModels.Contains(domain.Name + "." + capability.Model) && !FederationCoverage.HasWholePhrase(filters[i].Text, capability))
                return Outcome("UNSUPPORTED", $"No available domain publishes a capability for '{subject} {filters[i].Text}'.", fingerprint, w, []);
        }

        if (ambiguousSubject is not null) return ambiguousSubject;

        // 4. Compile with the shared composer over the normalized grounding view (spans point into that view).
        var view = new StringBuilder();
        var viewRequirements = new List<WorkflowIntentComposer.Requirement>();
        for (var i = 0; i < filters.Length; i++)
        {
            if (i > 0) view.Append(" | ");
            var start = view.Length;
            view.Append(normalized[i]);
            viewRequirements.Add(new WorkflowIntentComposer.Requirement(filters[i].Id, normalized[i], start, view.Length, []));
        }
        var composed = WorkflowIntentComposer.Compose(new WorkflowIntentComposer.Proposal(view.ToString(), viewRequirements), documents,
            MinimumScore, MinimumMargin);
        if (!composed.Executable) return Outcome(composed.Status, composed.Message, fingerprint, w, []);
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var s in composed.Plan!.Steps)
        {
            var capability = s.BusinessService!;
            if (!seen.Add(s.Domain + "." + capability)) continue; // two phrasings of the same capability run once
            var text = filters.First(r => r.Id == s.Id).Text;
            steps.Add(new FederatedStep(s.Id, s.Domain, capability, s.Version, text, ["subject"], s.RequiredClaims, s.MetadataFingerprint));
        }
        return new FederatedPlan("PLANNED", "Every requirement grounds to exactly one domain capability.", fingerprint, w.Name, steps, []);
    }

    private static bool HidesSecondCondition(string normalized, IReadOnlyList<IntentDomainMetadata> documents)
    {
        var tokens = normalized.Length == 0 ? [] : normalized.Split(' ');
        if (tokens.Length < 2 * SplitMinimumTokens) return false;
        var parts = new List<string>();
        for (var k = SplitMinimumTokens; k <= tokens.Length - SplitMinimumTokens; k++)
        {
            parts.Add(string.Join(' ', tokens.Take(k)));
            parts.Add(string.Join(' ', tokens.Skip(k)));
        }
        var grounding = WorkflowLexicalGrounder.Ground(parts, documents, 0, 0, 20);
        for (var k = 0; k < parts.Count; k += 2)
        {
            var left = TopService(grounding.Requirements[k].Candidates);
            var right = TopService(grounding.Requirements[k + 1].Candidates);
            if (left is not null && right is not null && left.Score >= SplitMinimumScore && right.Score >= SplitMinimumScore
                && !(left.Domain == right.Domain && left.Name == right.Name)) return true;
        }
        return false;
    }

    private static WorkflowIntentCandidate? TopService(IEnumerable<WorkflowIntentCandidate> candidates) =>
        candidates.Where(c => c.Kind == "service").OrderByDescending(c => c.Score)
            .ThenBy(c => c.Domain, StringComparer.Ordinal).ThenBy(c => c.Name, StringComparer.Ordinal).FirstOrDefault();

    private static FederatedPlan Outcome(string status, string message, string fingerprint, FoundgineYamlFederatedWorkflow w,
        IReadOnlyList<FederatedClarification> clarifications) => new(status, message, fingerprint, w.Name, [], clarifications);

    internal static string Sha256(string value) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(value)));
}
