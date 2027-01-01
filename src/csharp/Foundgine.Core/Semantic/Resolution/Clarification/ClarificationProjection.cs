namespace Foundgine.Core.Semantic.Resolution.Clarification;

/// <summary>A caller-safe clarification choice. The opaque id is a request-local selector,
/// not an execution token and must never be accepted as authorization.</summary>
public sealed record ClarificationChoice(string Id, string Label);

/// <summary>Disclosure-safe projection of internal grounding evidence.</summary>
public sealed record ClarificationProjection(
    bool RequiresClarification,
    string Prompt,
    IReadOnlyList<ClarificationChoice> Choices);

/// <summary>
/// Projects internal grounding interpretations into caller-visible choices. Authorization is
/// evaluated before the label callback; labels must be application-authored, disclosure-safe
/// text and must not be derived from hidden semantic metadata. This class never exposes scores,
/// signatures, entity/field/relationship identifiers, lexical evidence, or rejection counts.
/// </summary>
public static class AuthorizationAwareClarificationProjector
{
    public static ClarificationProjection Project(
        GroundingDecision decision,
        Func<GroundingInterpretation, bool> canDisclose,
        Func<GroundingInterpretation, string> safeLabel)
    {
        ArgumentNullException.ThrowIfNull(decision);
        ArgumentNullException.ThrowIfNull(canDisclose);
        ArgumentNullException.ThrowIfNull(safeLabel);

        if (decision.Outcome != GroundingOutcome.RequiresClarification)
            return new(false, string.Empty, []);

        var visible = new List<ClarificationChoice>();
        foreach (var interpretation in decision.CompetingInterpretations)
        {
            if (!canDisclose(interpretation)) continue;
            var label = safeLabel(interpretation);
            if (string.IsNullOrWhiteSpace(label))
                throw new InvalidOperationException("A disclosed clarification choice requires a non-empty safe label.");
            visible.Add(new($"choice-{visible.Count + 1}", label));
        }

        // Deliberately do not reveal whether hidden interpretations existed.
        return visible.Count == 0
            ? new(false, string.Empty, [])
            : new(true, "Which of these options did you mean?", visible.AsReadOnly());
    }
}
