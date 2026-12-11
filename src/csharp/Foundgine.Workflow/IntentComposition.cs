using System.Security.Cryptography;
using System.Text;

namespace Foundgine.Workflow;

/// <summary>Validates an untrusted intent decomposition and compiles grounded service/subworkflow candidates.</summary>
public static class WorkflowIntentComposer
{
    public const int MaxRequirements = 32;

    /// <summary>Every requirement must preserve its exact source span; dependencies are explicit, never guessed.</summary>
    public sealed record Requirement(string Id, string Text, int SourceStart, int SourceEnd,
        IReadOnlyList<string> DependsOn);
    public sealed record Proposal(string OriginalIntent, IReadOnlyList<Requirement> Requirements);
    public sealed record MetadataSnapshot(string Domain, string MetadataVersion, string Fingerprint);
    public sealed record Step(string Id, string Domain, string Kind, string Capability, string Version,
        string? BusinessService, IReadOnlyList<string> DependsOn, IReadOnlyList<string> Capabilities,
        IReadOnlyList<string> RequiredClaims, IntentEvidenceReference? Input, IntentEvidenceReference? Output,
        string MetadataFingerprint);
    public sealed record Plan(string SourceIntentFingerprint, IReadOnlyList<MetadataSnapshot> Metadata,
        IReadOnlyList<Step> Steps);
    public sealed record CompositionResult(string Status, string Message, Plan? Plan,
        IReadOnlyList<WorkflowIntentGrounding> Grounding)
    {
        public bool Executable => Status == "COMPILED" && Plan is not null;
    }

    /// <summary>Provider boundary. AI implementations should run in an Activity; their output is always validated.</summary>
    public interface IIntentRequirementInterpreter
    {
        Task<Proposal> InterpretAsync(string originalIntent, CancellationToken cancellationToken = default);
    }

    public static Proposal Validate(Proposal proposal)
    {
        ArgumentNullException.ThrowIfNull(proposal);
        if (string.IsNullOrWhiteSpace(proposal.OriginalIntent))
            throw new ArgumentException("Original intent is required.", nameof(proposal));
        if (proposal.Requirements is null || proposal.Requirements.Count is < 1 or > MaxRequirements)
            throw new ArgumentException($"Intent decomposition must contain 1 to {MaxRequirements} requirements.", nameof(proposal));
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var requirement in proposal.Requirements)
        {
            if (requirement is null || string.IsNullOrWhiteSpace(requirement.Id) ||
                !System.Text.RegularExpressions.Regex.IsMatch(requirement.Id, "^[a-z][a-z0-9-]{0,31}$") || !ids.Add(requirement.Id))
                throw new ArgumentException("Requirement IDs must be unique lowercase identifiers.", nameof(proposal));
            if (string.IsNullOrWhiteSpace(requirement.Text) || requirement.SourceStart < 0 ||
                requirement.SourceEnd <= requirement.SourceStart || requirement.SourceEnd > proposal.OriginalIntent.Length ||
                !string.Equals(proposal.OriginalIntent[requirement.SourceStart..requirement.SourceEnd], requirement.Text, StringComparison.Ordinal))
                throw new ArgumentException($"Requirement '{requirement.Id}' must preserve an exact source span.", nameof(proposal));
            if (requirement.DependsOn is null || requirement.DependsOn.Distinct(StringComparer.Ordinal).Count() != requirement.DependsOn.Count ||
                requirement.DependsOn.Contains(requirement.Id, StringComparer.Ordinal))
                throw new ArgumentException("Requirement dependencies must be unique and cannot reference themselves.", nameof(proposal));
        }
        var spans = proposal.Requirements.OrderBy(x => x.SourceStart).ToArray();
        for (var i = 1; i < spans.Length; i++)
            if (spans[i].SourceStart < spans[i - 1].SourceEnd)
                throw new ArgumentException("Requirement source spans cannot overlap.", nameof(proposal));
        foreach (var requirement in proposal.Requirements)
            foreach (var dependency in requirement.DependsOn)
                if (!ids.Contains(dependency)) throw new ArgumentException($"Unknown dependency '{dependency}'.", nameof(proposal));
        _ = TopologicalRequirements(proposal.Requirements);
        return proposal with { Requirements = proposal.Requirements.ToArray() };
    }

    /// <summary>Only executable Service/Subworkflow matches are compiled. Model matches are evidence, never dispatch targets.</summary>
    public static CompositionResult Compose(Proposal raw, IReadOnlyList<IntentDomainMetadata> domains,
        double minimumScore = 0.20, double minimumMargin = 0.05)
    {
        var proposal = Validate(raw);
        if (domains is null || domains.Count == 0) return Rejected("No domain metadata snapshots were supplied.", []);
        foreach (var domain in domains) domain.Validate();
        if (domains.Select(x => x.Domain).Distinct(StringComparer.OrdinalIgnoreCase).Count() != domains.Count)
            throw new ArgumentException("Domain metadata snapshots must have unique domain identities.", nameof(domains));
        var grounding = WorkflowLexicalGrounder.Ground(proposal.Requirements.Select(x => x.Text).ToArray(), domains,
            minimumScore, 0, 20);
        var steps = new List<Step>();
        for (var i = 0; i < proposal.Requirements.Count; i++)
        {
            var requirement = proposal.Requirements[i];
            var ranked = grounding.Requirements[i].Candidates
                .Where(x => x.Kind is "service" or "subworkflow")
                .OrderByDescending(x => x.Score).ThenBy(x => x.Domain, StringComparer.Ordinal)
                .ThenBy(x => x.Kind, StringComparer.Ordinal).ThenBy(x => x.Name, StringComparer.Ordinal).ToArray();
            if (ranked.Length == 0 || ranked[0].Score < minimumScore)
                return Rejected($"No executable service or subworkflow grounds requirement '{requirement.Id}'.", grounding.Requirements);
            var selected = ranked[0];
            var sameKind = ranked.Where(x => x.Kind == selected.Kind).ToArray();
            var margin = sameKind.Length > 1 ? sameKind[0].Score - sameKind[1].Score : sameKind[0].Score;
            if (margin < minimumMargin)
                return Rejected($"Requirement '{requirement.Id}' has ambiguous {selected.Kind} capabilities.", grounding.Requirements);
            var domain = domains.SingleOrDefault(x => string.Equals(x.Domain, selected.Domain, StringComparison.Ordinal))
                ?? throw new ArgumentException("Selected domain is absent from the metadata snapshots.");
            string subworkflowName, subworkflowVersion;
            string? businessService = null;
            IReadOnlyList<string> capabilities;
            IReadOnlyList<string> claims;
            IntentEvidenceReference? input = null, output = null;
            if (selected.Kind == "service")
            {
                var service = domain.Services.SingleOrDefault(x => x.Name == selected.Name && x.Version == selected.Version)
                    ?? throw new ArgumentException("Selected service is absent from its metadata snapshot.");
                var mapped = domain.Subworkflows.Where(x => x.Services.Contains(service.Name, StringComparer.Ordinal) ||
                    (string.Equals(service.Implementation.Type, "workflow", StringComparison.OrdinalIgnoreCase) &&
                     string.Equals(service.Implementation.Workflow, x.Name, StringComparison.Ordinal))).ToArray();
                if (mapped.Length != 1)
                    return Rejected(mapped.Length == 0
                        ? $"Service '{service.Name}' has no published semantic subworkflow."
                        : $"Service '{service.Name}' maps to multiple subworkflows and needs disambiguation.", grounding.Requirements);
                var subworkflow = mapped[0];
                ValidateSubworkflowModels(subworkflow, domains);
                subworkflowName = subworkflow.Name; subworkflowVersion = subworkflow.Version;
                businessService = service.Name;
                capabilities = service.Capabilities.Concat(subworkflow.Capabilities).Distinct(StringComparer.Ordinal).ToArray();
                claims = service.RequiredClaims.Concat(subworkflow.RequiredClaims).Distinct(StringComparer.Ordinal).ToArray();
                input = service.Input; output = service.Output;
            }
            else
            {
                var subworkflow = domain.Subworkflows.SingleOrDefault(x => x.Name == selected.Name && x.Version == selected.Version)
                    ?? throw new ArgumentException("Selected subworkflow is absent from its metadata snapshot.");
                ValidateSubworkflowModels(subworkflow, domains);
                subworkflowName = subworkflow.Name; subworkflowVersion = subworkflow.Version;
                capabilities = subworkflow.Capabilities; claims = subworkflow.RequiredClaims;
            }
            steps.Add(new Step(requirement.Id, selected.Domain, "subworkflow", subworkflowName, subworkflowVersion,
                businessService, requirement.DependsOn, capabilities, claims, input, output, domain.Fingerprint));
        }
        var snapshots = domains.OrderBy(x => x.Domain, StringComparer.Ordinal)
            .Select(x => new MetadataSnapshot(x.Domain, x.MetadataVersion, x.Fingerprint)).ToArray();
        var plan = new Plan(Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(proposal.OriginalIntent))).ToLowerInvariant(),
            snapshots, TopologicalSteps(steps));
        return new CompositionResult("COMPILED", "All requirements have unique grounded execution capabilities.", plan, grounding.Requirements);
    }

    private static void ValidateSubworkflowModels(IntentSubworkflowMetadata subworkflow,
        IReadOnlyList<IntentDomainMetadata> domains)
    {
        foreach (var reference in subworkflow.Models)
        {
            var owner = domains.SingleOrDefault(x => string.Equals(x.Domain, reference.Domain, StringComparison.OrdinalIgnoreCase));
            if (owner is null || !owner.Models.Any(x => x.Name == reference.Name && x.Version == reference.Version))
                throw new ArgumentException($"Subworkflow '{subworkflow.Name}' references unpublished model '{reference.Domain}.{reference.Name}@{reference.Version}'.");
        }
    }

    private static CompositionResult Rejected(string message, IReadOnlyList<WorkflowIntentGrounding> grounding) =>
        new("NEEDS_CLARIFICATION", message, null, grounding);

    private static IReadOnlyList<Requirement> TopologicalRequirements(IReadOnlyList<Requirement> source)
    {
        var output = new List<Requirement>(); var done = new HashSet<string>(StringComparer.Ordinal);
        while (output.Count < source.Count)
        {
            var progressed = false;
            foreach (var requirement in source)
                if (!done.Contains(requirement.Id) && requirement.DependsOn.All(done.Contains))
                { output.Add(requirement); done.Add(requirement.Id); progressed = true; }
            if (!progressed) throw new ArgumentException("Requirement dependency graph contains a cycle.");
        }
        return output;
    }

    private static IReadOnlyList<Step> TopologicalSteps(IReadOnlyList<Step> source)
    {
        var output = new List<Step>(); var done = new HashSet<string>(StringComparer.Ordinal);
        while (output.Count < source.Count)
        {
            var progressed = false;
            foreach (var step in source)
                if (!done.Contains(step.Id) && step.DependsOn.All(done.Contains))
                { output.Add(step); done.Add(step.Id); progressed = true; }
            if (!progressed) throw new ArgumentException("Execution graph contains a dependency cycle.");
        }
        return output;
    }
}
