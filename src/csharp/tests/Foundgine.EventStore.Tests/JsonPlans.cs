using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Runtime;

namespace Foundgine.EventStore.Tests;

/// <summary>
/// A test-only serializer covering just what these tests send: flat field selections, one int field filter and a
/// limit. It refuses anything else. <c>onDecode</c> lets a test imitate a serializer that loses information.
/// </summary>
internal sealed class JsonPlans(Func<SemanticQueryOptions, SemanticQueryOptions> onDecode)
    : IFoundgineGatewayExportPlanCodec
{
    private sealed record Wire(
        ulong Root, ulong[] Fields, ulong FilterField, SemanticFilterOperator Operator, int Value, int Limit,
        string ApprovalId, string Fingerprint, string ModelVersion, int[] Versions, string ApprovedBy,
        DateTimeOffset ApprovedAt);

    public string EncodePlan(PlanApproval plan)
    {
        var request = plan.Request;
        var options = request.Options;
        if (request.Security is not null
            || options is not
            {
                Filter: SemanticFieldFilter { Value: int value } filter, Limit: int limit,
                Order: null, Offset: null, After: null, RelatedAuthorization: null
            }
            || request.Selections.Any(s => s.Field is null || s.Children.Count != 0))
            throw new NotSupportedException("Not supported by this test serializer.");

        return JsonSerializer.Serialize(new Wire(
            request.Root.Value, request.Selections.Select(s => s.Field!.Value.Value).ToArray(),
            filter.Field.Value, filter.Operator, value, limit, plan.ApprovalId, plan.PlanFingerprint,
            plan.SemanticModelVersion,
            [plan.CapabilityContractVersion, plan.CapabilityVersion, plan.IntentVersion, plan.PlanVersion],
            plan.ApprovedBy, plan.ApprovedAt));
    }

    public PlanApproval DecodePlan(string payload)
    {
        var wire = JsonSerializer.Deserialize<Wire>(payload)!;
        var options = new SemanticQueryOptions(
            new SemanticFieldFilter(new FieldId(wire.FilterField), wire.Operator, wire.Value), Limit: wire.Limit);
        var request = new SemanticRequest(new EntityId(wire.Root),
            [.. wire.Fields.Select(f => new SemanticSelection(new FieldId(f), null, []))], onDecode(options));
        return new PlanApproval(request, wire.ApprovalId, wire.Fingerprint, wire.ModelVersion, wire.Versions[0],
            wire.Versions[1], wire.Versions[2], wire.Versions[3], wire.ApprovedBy, wire.ApprovedAt);
    }
}
