using Foundgine.Core.Semantic.Resolution;
using Foundgine.Core.Semantic.Resolution.Clarification;
using Xunit;

namespace Foundgine.Semantics.Tests.Clarification;

public sealed class AuthorizationAwareClarificationProjectorTests
{
    private static GroundingInterpretation Candidate(string signature) =>
        new([], 0.9, default, signature);

    [Fact]
    public void Hidden_interpretations_are_not_projected_or_labelled()
    {
        var visible = Candidate("visible-internal-signature");
        var hidden = Candidate("secret-customer-field-signature");
        var decision = new GroundingDecision("customer", GroundingOutcome.RequiresClarification,
            null, [visible, hidden], "internal reason", []);
        var labelled = new List<GroundingInterpretation>();

        var projection = AuthorizationAwareClarificationProjector.Project(
            decision, x => ReferenceEquals(x, visible), x => { labelled.Add(x); return "Customer records"; });

        Assert.True(projection.RequiresClarification);
        Assert.Single(projection.Choices);
        Assert.Equal("Customer records", projection.Choices[0].Label);
        Assert.Equal("choice-1", projection.Choices[0].Id);
        Assert.Single(labelled);
        Assert.DoesNotContain("secret", projection.Prompt, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("signature", projection.Prompt, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void No_disclosable_interpretations_produces_no_prompt()
    {
        var decision = new GroundingDecision("customer", GroundingOutcome.RequiresClarification,
            null, [Candidate("hidden")], "internal", []);
        var projection = AuthorizationAwareClarificationProjector.Project(decision, _ => false,
            _ => throw new Xunit.Sdk.XunitException("Hidden candidates must not be labelled."));
        Assert.False(projection.RequiresClarification);
        Assert.Empty(projection.Choices);
    }

    [Fact]
    public void Non_clarification_outcome_is_not_projected()
    {
        var decision = new GroundingDecision("customer", GroundingOutcome.Committed,
            Candidate("committed"), [], "internal", []);
        var projection = AuthorizationAwareClarificationProjector.Project(decision,
            _ => throw new Xunit.Sdk.XunitException("Authorization callback must not run."),
            _ => throw new Xunit.Sdk.XunitException("Label callback must not run."));
        Assert.False(projection.RequiresClarification);
    }
}
