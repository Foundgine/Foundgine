using System.Security.Cryptography;
using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Runtime;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Capabilities;
using Foundgine.Runtime.Security.Warrants;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.SupplyChain.Advanced.Yaml.Mutation;

/// <summary>
/// Puts the sample's order commands behind <see cref="FoundgineMutationEngine"/> with
/// <see cref="FoundgineMutationEngine.RequireApproval"/> on. The engine refuses direct execution and execution by
/// the approver; the typed order services still do the writes.
/// </summary>
public sealed class SupplyChainMutationGate
{
    private const string Issuer = "supplychain-sample";
    private const string Audience = "supplychain-mutations";
    private const string KeyId = "sample-host-key";

    private static readonly EntityId Order = new(1);
    private static readonly FieldId Id = new(1);
    private static readonly FieldId Tool = new(2);
    private static readonly FieldId Command = new(3);
    private static readonly FieldId Actor = new(4);
    private static readonly FieldId Tenant = new(5);
    private static readonly FieldId Receipt = new(6);

    // A per-process demo key. A real host takes warrants from its identity system and keeps keys outside the process.
    private readonly RSA _key = RSA.Create(2048);
    private readonly IReadOnlyList<CapabilityGrant> _grants;
    private readonly FoundgineMutationEngine _engine;

    public SupplyChainMutationGate(PlaceOrderService place, CancelOrderService cancel)
    {
        var model = new SemanticModelBuilder().Entity(Order, "Order", o => o
            .Identity(Id, "Id")
            .Field(Tool, "Tool", typeof(string))
            .Field(Command, "Command", typeof(string))
            .Field(Actor, "Actor", typeof(string))
            .Field(Tenant, "Tenant", typeof(string))).Build();
        // The dispatcher checks role and the order services check tenant and ownership.
        var policy = new AllowAllSemanticAuthorizationPolicy();
        _grants = SemanticCapabilityContractDiscovery.Describe(model, policy).Capabilities
            .Select(c => new CapabilityGrant(c.Id, c.Operation)).ToArray();
        var columns = new Dictionary<FieldId, ColumnId?>
        {
            [Id] = new ColumnId(1), [Tool] = new ColumnId(2), [Command] = new ColumnId(3),
            [Actor] = new ColumnId(4), [Tenant] = new ColumnId(5)
        };
        var schema = new Schema(new MutationEntitySchema(Order, "Order",
            columns.Values.Select(x => x!.Value).ToHashSet(), columns, columns[Id]));
        _engine = new FoundgineMutationEngine(schema, policy, new Provider(place, cancel), model,
            new Keys(_key), Issuer, new MemorySecurityWarrantReplayStore(), null,
            new MemorySecurityWarrantRevocationStore())
        { RequireApproval = true };
    }

    /// <summary>
    /// Builds the request the engine authorizes. <paramref name="actor"/> is the person the order change belongs to
    /// (the approver) and is set by the host, never read from the payload. <paramref name="caller"/> is who is
    /// calling now.
    /// </summary>
    public SemanticMutationRequest Request(string tool, string payload, string actor, string caller, string tenant)
    {
        SemanticMutationField[] fields =
        [
            new(Tool, tool), new(Command, payload), new(Actor, actor), new(Tenant, tenant)
        ];
        // The operation kind is the same for both tools; the tool name is part of the approved plan.
        var operation = SemanticMutationBuilder.Create(Order, fields);
        var now = DateTimeOffset.UtcNow;
        var warrant = SecurityWarrantSigner.Sign(new SecurityWarrant(Guid.NewGuid().ToString("N"), Issuer, caller,
            Audience, _grants, SecurityWarrantConstraints.Unrestricted, now.AddSeconds(-5), now.AddMinutes(1),
            Guid.NewGuid().ToString("N"), KeyId, null, []), _key);
        return new(new SemanticMutationOperationGraph([operation]),
            new SecurityExecutionContext(warrant, caller, Audience, tenant, null));
    }

    public string Plan(SemanticMutationRequest request) => _engine.DryRun(request).PlanFingerprint;

    public MutationPlanApproval Approve(SemanticMutationRequest request, string approvedBy) =>
        _engine.Approve(request, approvedBy);

    /// <summary>Always refused, because approval is required.</summary>
    public Task<MutationExecutionResult> ExecuteDirectAsync(SemanticMutationRequest request,
        CancellationToken cancellationToken) => _engine.ExecuteAsync(request, null, cancellationToken);

    public async Task<MutationReceipt> ExecuteApprovedAsync(MutationPlanApproval approval, string correlationId,
        CancellationToken cancellationToken)
    {
        var context = new ExecutionContext(new Dictionary<string, object?>
        {
            [ExecutionContextKeys.CorrelationId] = correlationId
        });
        var result = await _engine.ExecuteApprovedAsync(approval, context, cancellationToken).ConfigureAwait(false);
        return (MutationReceipt)result.Result.Results[0].ReturnedValues![Receipt]!;
    }

    private sealed class Keys(RSA key) : ISecurityWarrantKeyResolver
    {
        public RSA Resolve(string keyId) => keyId == KeyId ? key : throw new UnauthorizedAccessException("Unknown key.");
    }

    private sealed class Schema(MutationEntitySchema order) : IMutationSchema
    {
        public MutationEntitySchema GetEntity(EntityId id) => id == Order ? order : throw new KeyNotFoundException();
        public MutationRelationshipSchema GetRelationship(RelationshipId id) => throw new KeyNotFoundException();
    }

    /// <summary>In-memory provider. It reads the command from the plan the engine approved, not from the caller.</summary>
    private sealed class Provider(PlaceOrderService place, CancelOrderService cancel)
        : IMutationBatchExecutionProvider, IMutationSecurityConformanceEvaluator
    {
        private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

        public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context)
        {
            var values = ir.Operations.Single().Fields.ToDictionary(f => f.Column.Value, f => (string)f.Value!);
            var (tool, payload, actor, tenant) = (values[2], values[3], values[4], values[5]);
            var trace = (string)context.EffectiveValues[ExecutionContextKeys.CorrelationId]!;
            var receipt = tool switch
            {
                "place_order" => place.Place(actor, tenant,
                    JsonSerializer.Deserialize<PlaceOrderCommand>(payload, Json)!, trace),
                "cancel_order" => cancel.Cancel(actor, tenant,
                    JsonSerializer.Deserialize<CancelOrderCommand>(payload, Json)!, trace),
                _ => throw new ArgumentException("Unknown mutation tool.")
            };
            return new([new MutationResult(1, new Dictionary<FieldId, object?> { [Receipt] = receipt })]);
        }

        public MutationSecurityConformanceResult Evaluate(ExecutionMutationIR ir) =>
            new(GetType().FullName!, ir.RequiredSecurityInvariants, []);
    }
}
