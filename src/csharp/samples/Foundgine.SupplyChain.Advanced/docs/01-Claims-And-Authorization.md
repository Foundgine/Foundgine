# Claims and Authorization

Files: `Semantic/Semantics/SupplyChainModel.cs`, `Semantic/Semantics/Configuration/SupplyChainAuthorizationConfiguration.cs`,
`Foundgine.Runtime/Authorization/Claims/*.cs`.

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
   has its own `IClaimValidator` registered by `SupplyChainAuthorizationConfiguration.ClientClaims`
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
   `SupplyChainAuthorizationConfiguration`). The horizon ceiling matters specifically
   because without it, a caller could hand-write an expiry decades out and
   have the evidence trusted as if it never expired.

## Runtime helpers versus sample configuration

`ClientClaimsValidator`, `ClaimSchema`, `ClaimSchemaBuilder`, `IClaimValidator`,
`IdentitySpoofingValidator`, `CrossFieldClaimValidator`, and
`ModelClaimValidator` are reusable runtime infrastructure. They live in
`Foundgine.Runtime.Authorization.Claims`, not in this sample. Other projects
should reference the runtime package rather than copy these implementations.

The sample owns its vertical-specific claim declarations in the same fluent
configuration class as its authorization rules:
`SupplyChainAuthorizationConfiguration` declares the reserved identity names,
read-only marker format, transport-only formats (`max_rows`, `not_after`), and
seven-day evidence expiry policy. `ValidateModelClaims(model)` supplies the
scope/evidence validators directly from the fluent authorization declaration,
so those formats are not restated in a separate schema class.

## Why a `ClaimSchema` object instead of static fields

`ClaimSchema` bundles the reserved-key set, the hostile subset, the per-key
validators, and the expiry rules into one instance
(`SupplyChainAuthorizationConfiguration.ClientClaims`) rather than hard-coding them as static
fields on the validator itself. The stated reason (`ClaimSchema`'s own doc
comment): a different vertical, tenant, or schema version can build its own
instance and reuse `IdentitySpoofingValidator` / `CrossFieldClaimValidator` /
`ClientClaimsValidator` from the runtime package unchanged — those three are generic over
_any_ `ClaimSchema`, and `SupplyChainAuthorizationConfiguration` is the place for all SupplyChain-specific
claim rules, alongside the fluent authorization declarations.

## The authorization policy itself: one fluent declaration

The authoritative role and claim contract is declared in
`Semantic/Semantics/Configuration/SupplyChainAuthorizationConfiguration.cs` with
`model.Authorization<SupplyChainActor>(...)` and its client-claim schema builder.
That declaration owns actor claim binding, the read-only marker, entity grants,
row predicates, field selection, relationship
permissions, write operations, and the evidence-conditioned
`inventory.reconcile` capability. It is compiled by `BuildAuthorization()` and
consumed by `SupplyChainAuthorization.Create(...)`; the sample no longer rebuilds
those static rules through `SemanticAuthorizationConfiguration` callbacks.

`SupplyChainAuthorization` is generated from that configuration. It passes the
server-authenticated tenant and role, plus validated claims, to the runtime
policy. Request-specific restrictions are declared too: `ReadOnlyWhen(...)` in
`SupplyChainModel`, and `ClaimScope<T>(...)` in the `Warehouse` and
`InventoryLot` configurations. They can only remove access.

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
in the fluent model. Claim scopes and read-only rules cannot introduce a
new role grant. `AuthorizationPolicyTests.cs`,
`SensitiveFieldAuthorizationTests.cs`, and `SemanticModelTests.cs` cover those
contracts and the runtime narrowing behavior.

A warehouse scope narrows `GetPredicate(..., Read)`. It does not narrow the
decision returned for a named capability such as `inventory.reconcile`.

## Why claims narrow predicates instead of replacing them

The fluent model always supplies the tenant predicate for `Supplier` and
`Warehouse` reads. If a validated `warehouse` allow-list is present, the runtime
policy adds a second predicate and ANDs it with the tenant predicate. A claim
cannot replace the tenant predicate or create an OR exception around it. For
`InventoryLot`, which has no tenant predicate in this sample's fluent contract,
the warehouse allow-list is still applied directly to `WarehouseId`.

## Navigating ids

Ids are generated from the configuration, so nothing is spelled by hand:

```csharp
var supplier = FoundgineAuthorizationModel.Supplier;   // using Foundgine.Runtime.Authorization;
policy.CanAccessRelationship(supplier, supplier.SupplierIncidents);
policy.CanAccessRelationship(supplier, supplier.Relationship(x => x.Incidents));
```

Logical traversals (`Product.shipments`) have no generated member; resolve them with
`SupplyChainSemanticModel.Model`.
