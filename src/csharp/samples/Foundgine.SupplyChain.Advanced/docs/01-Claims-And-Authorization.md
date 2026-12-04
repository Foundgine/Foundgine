# Claims and Authorization

Files: `Authorization/SupplyChainAuthorization.cs`, `Authorization/ClientClaims.cs`,
`Authorization/Claims/*.cs`.

## The concept: identity vs. claims

The starter sample's authorization (`Foundgine.SupplyChain/Application/Authorization.cs`)
only has one kind of input: an `actor` + `token` pair, resolved server-side
into a fixed identity. This sample adds a second, deliberately weaker kind of
input: **claims** — extra context the _caller_ asserts on top of that
identity (`scope=read-only`, `warehouse=12,13`, `reason=...`, `change_ticket=...`).

The single rule that makes this safe, stated in `ClientClaimsValidator`'s own
doc comment and worth repeating because everything else follows from it:

> **Identity** (tenant, role) is never taken from the caller — it is resolved
> server-side from the actor/token pair. **Claims** are additional,
> caller-asserted context that can only ever _narrow_ what the policy already
> allows for the authenticated role. Claims are never additive to privilege.

## Why claims need their own validation pipeline

Because an MCP client can send arbitrary JSON, `ClientClaimsValidator.Validate`
treats every claim as hostile until proven otherwise, in this order:

1. **Reserved-identity-key check first, and it's a whole-request failure.**
   `IdentitySpoofingValidator` checks the raw claim keys against
   `ClaimSchema.ReservedIdentityKeys` (`role`, `tenant`, `actor`, `isadmin`,
   `permissions`, …) _before_ anything else runs. If any reserved key is
   present at all — even with a value that happens to match the caller's
   real identity — the **entire request** is rejected, not just that one
   claim. The doc comment on `IdentitySpoofingValidator` explains why:
   partially processing the rest of the call would still leak information
   about which other claims _would_ have been honored, and "a client that
   tries this once has demonstrated intent that should not be trusted with
   partial processing."
   - `HostileReservedIdentityKeys` (a subset: `isadmin`, `permissions`,
     `capabilities`, `scopes`) is classified `Hostile`; the rest of the
     reserved set is `Suspicious`. Both are rejected identically — the
     severity only exists so operators can triage differently, not to
     relax the fail-closed behavior.
2. **Per-key format validation.** Every _recognized_, non-identity key
   (`scope`, `warehouse`, `max_rows`, `reason`, `change_ticket`, `not_after`)
   has its own `IClaimValidator` registered on `SupplyChainClaimSchema.Default`
   — e.g. `warehouse` must be a comma-separated list of positive integer IDs, `change_ticket` must
   match `^CHG-\d{4,}$`. A malformed value is rejected _individually_; it
   doesn't fail the whole request, but any privilege that depended on it is
   evaluated as if the claim were absent.
3. **Unrecognized keys are dropped, not rejected wholesale.** Fail-closed on
   trust (an unrecognized key never grants anything), fail-open on noise (one
   unrecognized key doesn't sink the request) — the rejection is still
   reported back so a legitimate caller can see what was ignored.
4. **Cross-field / expiry validation.** `CrossFieldClaimValidator` enforces
   that evidence-bearing claims (`reason`, `change_ticket`) are only honored
   alongside a `not_after` expiry that (a) hasn't already passed and (b)
   doesn't exceed `ClaimSchema.MaxExpiryHorizon` (7 days, in
   `SupplyChainClaimSchema`). The horizon ceiling matters specifically
   because without it, a caller could hand-write an expiry decades out and
   have the evidence trusted as if it never expired.

## Why a `ClaimSchema` object instead of static fields

`ClaimSchema` bundles the reserved-key set, the hostile subset, the per-key
validators, and the expiry rules into one instance
(`SupplyChainClaimSchema.Default`) rather than hard-coding them as static
fields on the validator itself. The stated reason (`ClaimSchema`'s own doc
comment): a different vertical, tenant, or schema version can build its own
instance and reuse `IdentitySpoofingValidator` / `CrossFieldClaimValidator` /
`ClientClaimsValidator` completely unchanged — those three are generic over
_any_ `ClaimSchema`, and this file is the only place SupplyChain-specific
claim rules live.

## The authorization policy itself: one fluent declaration

The authoritative role contract is declared in
`Semantic/Semantics/SupplyChainModel.cs` with `model.Authorization<SupplyChainActor>(...)`.
That declaration owns entity grants, row predicates, field selection, relationship
permissions, write operations, and the evidence-conditioned
`inventory.reconcile` capability. It is compiled by `BuildAuthorization()` and
consumed by `SupplyChainAuthorization.Create(...)`; the sample no longer rebuilds
those static rules through `SemanticAuthorizationConfiguration` callbacks.

`SupplyChainAuthorization` is now a narrow runtime adapter. It projects the
server-authenticated tenant and role into a `ClaimsPrincipal`, compiles the
fluent model policy, and applies only request-specific restrictions that the
current typed declaration does not express:

- An optional `warehouse` claim is a comma-separated allow-list of 1–64 positive
  integer IDs. Each value is validated before use. Multiple values become an
  OR allow-list, and that list is ANDed with the fluent tenant predicate.
- An explicitly supplied empty warehouse scope denies every warehouse-scoped
  row. An absent scope does not add a warehouse restriction.
- `scope=read-only` denies writes without changing read grants.
- Evidence claims are projected only after `ClientClaimsValidator` accepts
  them; the fluent `inventory.reconcile` capability requires both `reason` and
  `change_ticket` and remains manager-only.

The role/entity/field/relationship/capability matrix is therefore authored once
in the fluent model. The adapter can narrow a decision but cannot introduce a
new role grant. `AuthorizationPolicyTests.cs`,
`SensitiveFieldAuthorizationTests.cs`, and `SemanticModelTests.cs` cover those
contracts and the runtime narrowing behavior.

## Why claims narrow predicates instead of replacing them

The fluent model always supplies the tenant predicate for `Supplier` and
`Warehouse` reads. If a validated `warehouse` allow-list is present, the runtime
adapter adds a second predicate and ANDs it with the tenant predicate. A claim
cannot replace the tenant predicate or create an OR exception around it. For
`InventoryLot`, which has no tenant predicate in this sample's fluent contract,
the warehouse allow-list is still applied directly to `WarehouseId`.

## A note on how relationship/field ids are resolved here — and why

`SupplyChainAuthorization.FieldIds`/`RelationshipIds` resolve ids by
**string name** at static-initialization time, e.g.:

```csharp
public static RelationshipId SupplierCertifications =>
    SupplyChainSemanticModel.Relationship("Supplier", "certifications");
```

If you read the walkthrough for the simpler `Foundgine.SupplyChain` starter,
you'll recognize this as the exact pattern that starter's semantic-model
wrapper _used to_ have — and which we replaced there with typed handles
(`SupplyChainSemantics.<Model>.Relationships.<Name>`) that are verified
against the compiled registry the first time they are used.

**We deliberately did not make that same change here**, for a reason this
sample's own `Infrastructure/README.md` states explicitly: _"there is
deliberately no hand-maintained structural model... replacing the AOT
producer with an EF/database/other metadata producer should not require
changes to semantic configuration."_ `SupplyChainSemanticModel.Build()` also
layers in **logical traversals** that don't exist in generated metadata at
all (`Product.shipments`, `Product.supplierIncidents` — see
`SupplyChainSemanticModel.cs`'s `Build()` method) alongside the structural
relationships. Any single lookup mechanism used everywhere in this file has
to handle both kinds uniformly, and only the runtime, name-based
`Model.Get(...).Relationships.Single(...)` lookup can — a
typed handle over the structural registry only exists for the structural
relationships, not the synthesized traversals.

The typo-safety typed handles would have bought you is instead
covered here by the test suite: `SemanticModelTests.cs` and
`MetadataProducerBoundaryTests.cs` resolve every id this file uses, so a
renamed or misspelled relationship fails a fast, deterministic unit test —
not a `Single()` throw discovered in production. If you're extending this
project and specifically want compile-time-checked ids for a _structural_
(non-traversal) relationship, add typed handles in the style of the starter's
`SupplyChainSemantics` (each one checked against the registry built by
`new SupplyChainModel().Build()`) — just know that using them here is a
deliberate trade against the "swap metadata producers freely" design goal,
not a strict improvement.

---

Next: [`02-High-Assurance-Scenarios.md`](./02-High-Assurance-Scenarios.md)
