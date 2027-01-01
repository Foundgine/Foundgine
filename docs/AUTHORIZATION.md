# Authorization

Foundgine treats authorization as part of semantic execution rather than as a
transport-specific check around execution.

The model has four important boundaries:

![PlantUML diagram: AUTHORIZATION, diagram 1](assets/authorization-plantuml-01.svg)

A policy can therefore describe a domain such as:

![PlantUML diagram: AUTHORIZATION, diagram 2](assets/authorization-plantuml-02.svg)

## Authorization in the canonical lifecycle

Authorization is stage 7 of the canonical lifecycle: **Caller → Intent → Semantic Model → Semantic Operation Graph → Retrieval → Resolution → Authorization → Plan Binding → Execution IR → Provider → Execution → Evidence**. Retrieval can discover candidates, but authorization evaluates the resolved operation graph under the trusted semantic contract.

![PlantUML diagram: AUTHORIZATION, diagram 3](assets/authorization-plantuml-03.svg)

A retrieval result, capability description, or caller-supplied claim never becomes authority merely because it helped construct intent.

## Semantic operation graph and authorization provenance

Authorization applies to the complete resolved semantic operation graph. The graph is validated before policy evaluation and the resulting decision is captured as immutable evidence.

![PlantUML diagram: AUTHORIZATION, diagram 4](assets/authorization-plantuml-04.svg)

The plan binding contains two identities:

- the semantic contract fingerprint;
- the authorization-decision fingerprint.

This is provenance, not a reusable permission token. A plan cannot be detached from the contract or authorization evidence that produced it. Rewrites must preserve the binding, and execution rejects mismatches.

The final provider execution gate adds a second proof: the provider artifact must be security-conformant for the exact `ExecutionIR` being executed.

## Conditional authorization

Conditional access is represented by the small provider-independent predicate
IR in `Foundgine.Core.Abstractions`.

For example:

```csharp
Expression<Func<UserContext, Employee, bool>> CanReadEmployee =>
    (user, employee) => user.TenantId == employee.TenantId;
```

The generator/policy layer can represent the condition as:

![PlantUML diagram: AUTHORIZATION, diagram 5](assets/authorization-plantuml-05.svg)

The expression tree is not retained and is never compiled or invoked by the
runtime. The predicate travels with the semantic graph into the
provider-independent execution plan.

Providers lower that predicate into their native representation. The SQL
provider, for example, turns the resource member into a storage column and
binds the context member as a runtime parameter.

## Capability discovery

Foundgine also exposes a provider-independent capability description through
`DescribeCapabilities()`.

This is intended for callers that need to understand what they can ask for,
including AI agents:

![PlantUML diagram: AUTHORIZATION, diagram 6](assets/authorization-plantuml-06.svg)

Capability discovery is **descriptive, not authoritative**. An agent or API
caller must never be trusted because it previously received a capability
snapshot. The execution pipeline evaluates authorization again before a plan
is produced.

The capability model reports `Denied`, `Allowed`, or `Conditional` for entity,
field, and relationship access. Policy implementation details are not exposed
as a requirement for the caller.

## Write authorization

Write access is explicitly opt-in. Existing read-only policies do not
accidentally become write-enabled.

Mutation authorization checks:

- entity write permission;
- field write permission for supplied values;
- field read permission for returned fields;
- read permission for fields and relationships used by mutation filters.

In both Java and C#, when authorizing a `SemanticOperation` (the engine path), or a resolved graph through the contract-aware overload (`authorize(contract, graph)` / `Authorize(contract, graph)`), read filters and ordering follow the same rule: a query that filters or orders on a field, relationship or entity the caller may not read is refused, because the shape of the result (row count, order) would otherwise reveal the hidden values. The older graph overload without a contract (`authorize(graph)` / `Authorize(graph)`) checks entities, fields and relationships only and copies the filter and ordering through unchanged; the engines do not use it, but it is public API, so prefer the contract-aware overload.

`MutationPlanner` remains structural. `MutationAuthorizer` applies the
semantic policy after planning and before provider compilation.

### Fluent grant authoring

The runtime fluent role builders expose entity mutation grants (`Create` / `Update` / `Delete` in C#, `create` / `update` / `delete` in Java), field grants (`FieldRead` / `FieldWrite`, `fieldRead` / `fieldWrite`), relationship grants (`RelationshipRead` / `RelationshipWrite`, `relationshipRead` / `relationshipWrite`), and named capabilities (`Capability`, `capability`). These declarations add to the same entity grant and do not implicitly grant entity read access or query-root eligibility. Declare `Read<TEntity>()` / `read(Entity.class)` separately when read access is intended.

Both languages support relationship grants by typed member reference and by semantic name (`RelationshipRead<TEntity>("semanticName")` / `relationshipRead(Entity.class, "semanticName")`, with matching write forms) for models whose semantic relationship names differ from CLR/Java member names. The AOT generators preserve literal semantic relationship names in generated IR. The model compiler validates named grants against declared relationships. Unsupported generator expressions must fail rather than silently omit restrictions; generated policy registration remains a separate integration step.

### Reusing one semantic type across roles

A semantic type does not need a separate copy for each business role. For example, both billing and shipping roles can read the same `Address` entity while receiving different row predicates and different related capabilities:

```csharp
model.Authorization<Actor>(auth =>
{
    auth.Claim(actor => actor.TenantId, "tenant_id");
    auth.Role("billing")
        .ReadWhere<Address>((actor, address) =>
            address.TenantId == actor.TenantId && address.Purpose == "Billing");
    auth.Role("shipping")
        .ReadWhere<Address>((actor, address) =>
            address.TenantId == actor.TenantId && address.Purpose == "Shipping");
});
```

The shared `Address` type is the semantic model; the role-specific predicates determine which rows each caller can read. Do not create duplicate `BillingAddress` and `ShippingAddress` entities solely to represent authorization roles.

### Export is a separate operation

Ordinary read access does not imply permission to export. Declare a named capability such as `Customer.Export` only for roles that may perform that operation. A read-only role must receive `Denied` for it.

The engine enforces export through `IFoundgineExportExecutor` (C# `ApproveExportPlan` / `ExecuteApprovedExportAsync`, Java `approveExportPlan` / `executeApprovedExportAsync`):

- Every entity the request touches needs its `<Entity>.Export` capability. A capability row predicate can only narrow the rows that ordinary read access allows.
- A warrant-backed request also needs an `export` grant for each of those capabilities. A warrant that delegates read only, for example to an agent, does not delegate export. A request without a security context has no warrant to check, so only the policy applies.
- A request with any part that is not permitted is refused as a whole. Nothing is silently dropped.
- The policy must declare that it grants named operations explicitly (`IExplicitNamedOperationPolicy`). The default named-operation lookup falls back to read access, so other policies are refused. The fluent policy qualifies. A custom policy must implement the interface and deny every named operation it did not declare.
- The checks run again at execution.

These are separate from ordinary reads: a caller who may read data can still retrieve it through `Execute`. Export approval controls the export path, not what a reader can copy. Use rate limits, page caps and data-loss controls for that.

### Export approval

`FoundgineGatewayExportApprovalService` (C# `Foundgine.Providers.Gateway.Approvals`, Java `com.foundgine.providers.gateway.approvals`) adds a two-person boundary:

1. A caller requests the export. No data is read.
2. A different subject in the same tenant, accepted by the host's approver check, reviews it and approves the plan fingerprint. There is no self-approval setting.
3. Only the requester can execute it, once, under their own current authority. The approval is consumed before execution, so a failed run needs a new request.

A pending or approved request can be rejected or revoked, and it expires (ten minutes by default, at most 24 hours). Each step writes evidence, and rows are returned only after completion evidence is stored. Supply `isApproverStillEligible` to check the approver again at execution; without it, revoke the approval when someone loses the role. The host exposes these operations itself; no HTTP or MCP endpoint is added.

Two stores are provided. The in-memory store is for development: it is not durable and not shared between replicas. `PostgresFoundgineGatewayExportApprovalStore` is durable and shared, and commits each state change with its evidence in one transaction. To use it:

- Apply the schema with `EventStoreMigrator` (migration `005_gateway_export_approvals`).
- Supply the export plan codec (C# `IFoundgineGatewayExportPlanCodec`, Java `FoundgineGatewayExportPlanCodec`) that serializes a plan, and wrap it in the encrypting codec to protect it at rest. Foundgine does not ship a serializer.
- Call `PurgeExpiredAsync` / `purgeExpired` periodically. Evidence is kept, so plan its retention.

Evidence rows reject update, delete and truncate through triggers, and the tables reject an approver equal to the requester. Neither protects against someone who can write to the tables directly or disable triggers: such a person can forge an approval. Give the application database role only the access it needs and keep it from owning the tables. Export evidence is not published to the outbox. Both tables hold a SHA-256 of the plan fingerprint, not the fingerprint itself, because the fingerprint contains filter and row-rule values.

### Safe clarification boundary

Grounding candidates and competing interpretations are internal semantic evidence, not automatically disclosure-safe prompt content. Do not serialize a raw `GroundingDecision`, `WorkflowIntentGrounding`, or domain metadata snapshot into a caller-facing clarification. The application boundary must project only choices the caller is permitted to know, and must avoid exposing hidden entity names, field names, candidate scores, policy details, or restricted relationship paths. Where no safe choice can be presented, use a generic clarification request instead. The current grounding records preserve diagnostic detail; a reusable authorization-aware clarification projection remains a separate integration requirement and must not be inferred from the presence of `NEEDS_CLARIFICATION`.

## Caching boundary

Authorization predicates must remain part of execution semantics.

A provider plan cache may safely reuse an already-authorized plan shape, but it must not turn:

```text
resource.TenantId == context.TenantId
```

into an authorization-free cached plan.

The intended model is:

![PlantUML diagram: AUTHORIZATION, diagram 7](assets/authorization-plantuml-07.svg)

Claims, roles, identity providers, and policy administration are deliberately
outside this layer. They can sit above Foundgine and produce semantic policy
decisions without becoming part of the Foundgine core.

## SupplyChain reference matrix

The `Foundgine.SupplyChain.Advanced` sample is the canonical worked example for the policy boundaries above. It deliberately mixes manual and generated semantic authoring and then applies a single provider-independent policy model to the resulting `SemanticModel`.

It demonstrates:

- entity allow/deny;
- field allow/deny;
- relationship allow/deny;
- conditional tenant predicates;
- opt-in write authorization;
- named-operation refinement;
- capability discovery as non-authoritative metadata; and
- MCP adversarial calls that attempt to cross those boundaries.

The sample also separates transport authentication from semantic authorization: the MCP server resolves a fixed actor/token into a tenant and role, then constructs the semantic policy for that actor. A caller cannot promote itself by supplying a different role in the semantic request.

---

Next: [Security](SECURITY.md)

## Authorization-aware clarification projection

Grounding results are internal evidence, not caller-facing API contracts. The resolver may retain
all structurally valid interpretations, lexical evidence, scores, signatures, and semantic
identifiers for planning and diagnostics. Applications must not serialize those objects directly
into clarification prompts or responses.

Use the C# `AuthorizationAwareClarificationProjector` or Java
`AuthorizationAwareClarificationProjector` at the application boundary. The projector evaluates
the disclosure predicate for each competing interpretation **before** invoking the safe-label
callback. Only authorized interpretations are returned. If none can be disclosed, the projection
contains no prompt or choices; it does not reveal whether hidden candidates existed.

Safe labels are application-authored presentation text. They must be produced from information
that the caller is independently permitted to see, and must not include raw candidate names,
field or relationship identifiers, lexical evidence, scores, signatures, policy names, or other
internal metadata. The projector intentionally omits candidate counts and rejection reasons.

Clarification choice IDs are request-local opaque selectors only. They are not capabilities,
warrants, authorization grants, or proof that a selected interpretation remains authorized.
When a caller selects a choice, the application must resolve it against server-side request state,
then perform normal planning and authorization again. Execution authorization must be checked at
execution time; clarification never grants execution authority. Expired or unknown choice IDs
must fail closed.

C# and Java implementations follow the same disclosure order and output contract. Their matching
regression tests verify that hidden interpretations are neither returned nor passed to the label
callback, that an all-hidden result produces no prompt, and that non-clarification outcomes do not
invoke projection callbacks.
