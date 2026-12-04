# AOT authorization generation contract

Status: **contract foundation**. This document defines the language-neutral intermediate representation (IR) consumed by the C# source generator and Java annotation processor. It does not claim that fluent authorization calls are already compiled into generated policies.

## Design invariants

1. Fluent declarations remain the authoring API. The IR is a normalized compiler input, not a second application-facing policy DSL.
2. C# and Java must produce byte-for-byte equivalent canonical IR for equivalent declarations.
3. Generated artifacts are ordinary source code. Runtime reflection, expression-tree inspection, and annotation scanning are not required to load generated policies.
4. The runtime authorization contract remains authoritative. Generated REST, GraphQL, and MCP adapters call the same contract and cannot independently reinterpret roles or capabilities.
5. Authorization is evaluated after semantic resolution. Candidate retrieval and grounding never grant authority.
6. Unknown, malformed, conflicting, or unsupported declarations fail generation; they never widen access.

## Compiler pipeline

`fluent declarations -> language front-end -> AuthorizationDeclarationIr -> validation/overlay resolution -> deterministic source emission -> generated policy + protocol adapters`

The IR deliberately uses stable semantic names and declaration IDs rather than CLR or JVM reflection objects. Type names are represented as fully-qualified source names only for generated binding to application types; authorization identity uses stable semantic IDs.

## IR contents

- `schemaVersion`: versioned compatibility boundary.
- `actorType`: fully-qualified source type name.
- `claims`: actor member, trusted principal claim name, scalar type.
- `entities`: semantic entity ID and source model type.
- `roles`: named role declarations.
- `grants`: entity read/write operations, optional row predicate, root/nested scope, field grants, relationship grants, and named capabilities.
- `predicate`: closed expression tree (`constant`, `actor`, `resource`, `equal`, `notEqual`, `and`, `or`, `not`). Arbitrary executable code is not serialized.
- `overlays`: explicit `add`, `override`, or `narrow` operations with provenance.

## Overlay rules

- `add` is additive and fails on duplicate identity.
- `override` replaces exactly the addressed declaration and requires an explicit override operation.
- `narrow` intersects the existing grant with the new constraint; it cannot add operations, fields, relationships, roots, or capabilities.
- An omitted declaration never means allow. A conflict never resolves by declaration order.
- Diagnostics include role, entity, member/capability, overlay source, and conflicting source.

## Generation contract

Each language front-end must emit the same normalized IR. The back-end must emit:

- a generated authorization descriptor;
- a generated policy factory bound to the host's authenticated identity accessor;
- field and relationship checks;
- operation and named-capability checks;
- a protocol-neutral authorization adapter consumed by REST, GraphQL, and MCP;
- a deterministic fingerprint over the canonical IR.

Protocol adapters may translate transport input to semantic operation names, but they may not contain role grants, row predicates, or independently maintained allow-lists.

## Compatibility and rollout

The first generated implementation must be parity-tested against the existing fluent runtime model in Shop. A generated policy is not enabled by default until it passes parity vectors for allow/deny, unauthenticated identities, malformed claims, multiple roles, row predicates, nested access, field/relationship access, writes, and named capabilities. Existing runtime declarations remain the fallback during migration; no sample is considered migrated merely because a descriptor was emitted.

## Overlay compiler (Checkpoint 9)

The C# and Java IR implementations now resolve role overlays in declaration order. `add` rejects duplicate entity grants, `override` replaces the target role's complete grant set, and `narrow` intersects operations, members, capabilities, scope, and row predicates. Resolved output is validated again and contains no overlay records. Overlay order is preserved during normalization because it is semantic. The generated-policy runtime factories invoke this resolver before creating the runtime model.

The current front ends still do not extract overlay declarations from fluent source, and the fluent authoring APIs do not yet expose the complete overlay contract. See `checkpoint-9-overlay-compilation.md` for the exact boundary and verification status.

## Generated typed declarations (Checkpoint 7)

The fluent front ends emit direct typed construction of `AuthorizationDeclarationIr` and its nested records. JSON is used only as an internal compile-time interchange representation; generated application code does not embed a JSON declaration or parse it during startup. The generated factory passes the typed declaration to the shared runtime authorization model factory. This removes one startup serialization boundary but does not expand the currently supported read-only authorization subset. See `AOT-AUTHORIZATION-GENERATION-CHECKPOINT-7.md`.
