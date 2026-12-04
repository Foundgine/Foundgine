using Foundgine.Core.Semantic.Capabilities;
using Foundgine.Core.Semantic.Security.Warrants;

namespace Foundgine.Core.Semantic.Security;


public sealed record SecurityCapabilityCompositionResult(
    bool IsSatisfied,
    IReadOnlyList<SemanticCapability> Components,
    IReadOnlyList<string> EffectiveSecurityInvariants,
    string? FailureReason)
{
    public static SecurityCapabilityCompositionResult Accepted(
        IReadOnlyList<SemanticCapability> components,
        IReadOnlyList<string> invariants) =>
        new(true, components, invariants, null);

    public static SecurityCapabilityCompositionResult Rejected(string reason) =>
        new(false, [], [], reason);
}
