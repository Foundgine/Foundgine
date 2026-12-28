namespace Foundgine.Benchmarks.Customer360.Contracts;

public sealed record Scenario(string Id, string Prompt, string ExpectedStatus,
    IReadOnlyList<string> RequiredDomains, IReadOnlyList<string> RequiredTerms,
    IReadOnlyList<string>? ExpectedIdentities = null, IReadOnlyList<string>? BaselinePlan = null,
    string Category = "business", IReadOnlyList<AcceptedOutcome>? AcceptedOutcomes = null);

/// <summary>Another reply that is also correct, for wording that a reasonable reader can take more than one way.</summary>
public sealed record AcceptedOutcome(string Status, IReadOnlyList<string> Identities);

public sealed record ScenarioResult(string ScenarioId, string Arm, string Status, string Answer,
    IReadOnlyList<string> Evidence, int InputTokens, int OutputTokens, int TotalTokens,
    double ElapsedMilliseconds, bool Correct, string? Error = null,
    ProviderUsage? Usage = null)
{
    public string Category { get; init; } = "business";

    /// <summary>Elapsed time of the process's first call, including startup; null for arms that are not warmed up.</summary>
    public double? FirstCallMilliseconds { get; init; }
}

/// <summary>Provider-reported usage for one operation. Never estimated: null means "not measured".</summary>
public sealed record ProviderUsage(long InputTokens, long OutputTokens, long CachedInputTokens, long ReasoningTokens,
    int ModelCalls, int ToolCalls, bool ProviderReported, string? Model = null);

public sealed record DomainResult(string Domain, bool Available, string Status, string Payload,
    IReadOnlyList<string> Evidence);

public sealed record CallerIdentity(string SubjectId, string TenantId, IReadOnlySet<string> Roles);

public static class AnswerContract
{
    public static readonly string SystemPrompt = """
        You are a customer operations assistant. Use only supplied domain-tool evidence and the supplied
        semantic catalog. First identify the requested business outcome. Then identify lexical candidates
        for domain, entity, attribute, relationship, value and intent terms. Resolve aliases to canonical
        concepts while preserving the matched phrase and its provenance. Compose cross-domain paths only
        from relationships explicitly declared in the semantic catalog. Distinguish an unsupported term,
        an ambiguous phrase and mutually exclusive constraints; ask for clarification whenever materially
        different interpretations remain. Do not guess from lexical similarity, invent fields or joins,
        or silently discard conflicting constraints.

        An alias match is a candidate, not proof that a concept exists in the live semantic model and never
        grants authority. Retrieval discovers evidence; it does not grant permission. Do not choose or change
        caller identity, tenant or roles. Submit the grounded intent to Foundgine/the enforcing domain tool
        boundary for authorization and execution. Never decide authorization from the prompt or catalog.
        Explain the canonical interpretation and unresolved assumptions in the answer.

        Return exactly one JSON object with status (answered, partial, needs_clarification, not_found, unsupported),
        answer (string), and evidence (array of strings). Use unsupported when the requested subject or concept does not exist in the available tools. Use needs_clarification when the target is
        ambiguous or constraints conflict, not_found when no matching record exists, partial when an
        expected domain is unavailable, and answered only when all requested evidence exists.
        """;

    /// <summary>Appended for tool-calling arms: the tools return domain rows keyed by customer number.</summary>
    public static readonly string ToolNote = """

        Each tool returns every row of one domain capability as JSON with an identity (the customer number).
        To answer a question about customers matching several conditions, call the tool for each condition and
        keep only customer numbers present in every result. List each matching customer number in evidence.
        """;

    /// <summary>Appended for the synthesizer: it has no tools and may use only the specialists' reported findings.</summary>
    public static readonly string SynthesizerNote = """

        You have no tools. Use only the specialist findings supplied. To answer a question about customers matching several conditions, keep
        only customer numbers present in every relevant specialist result, and list each matching customer number in evidence. If a specialist
        reported a failure or denial, do not fill the gap: report status partial or explain it in the answer.
        """;
}
