# Foundgine YAML Configuration Contract — v1

**Status:** Proposed shared contract for C# and Java implementation
**Schema:** `src/conformance/configuration/schema/foundgine.schema.json`
**Schema identifier:** `https://foundgine.io/schemas/configuration/v1/foundgine.schema.json`

## 1. Purpose and authority

This document defines the language-neutral declarative contract for Foundgine integration configuration. YAML is the authoring format; it is not a runtime representation. A C# or Java loader parses and validates the document, resolves host-owned references, and compiles it into the existing Foundgine configuration/`MetadataRegistry` pipeline. Runtime execution consumes normalized metadata only.

This contract does not define a second semantic engine, registry, dependency-injection container, authorization system, provider pipeline, or execution lifecycle.

## 2. Version dimensions

Three version dimensions are independent:

| Field | Meaning | Compatibility rule |
|---|---|---|
| `schemaVersion` | Version of this YAML document contract | Required integer; v1 is `1`. Unsupported versions fail closed. |
| `domain.version` | Version of the integration-domain declaration | Required opaque identifier; changing it denotes a new domain contract revision. |
| `models[].version` | Logical implementation version of an entity | Required; selects a concrete DB/API implementation. Never silently fall back. |
| `models[].contractVersion` | Version of the entity's public shape | Optional in v1; when omitted, it is treated as the entity `version` for compatibility. |

Foundgine's semantic metadata fingerprint is not a version field. It is derived from canonicalized, execution-affecting normalized configuration.

## 3. Top-level document

Required fields:

- `schemaVersion`: `1`.
- `domain`: `name`, `namespace`, and `version`.
- `models`: one or more entity model declarations.

Optional collections:

- `services`: stable references to host-registered executable implementations.
- `authentication`: credential/provider references; never secret values.
- `workflows`: references to workflow engines and workflow types.
- `mappings`: declarative mapping references.
- `extensions`: namespaced adapter-owned configuration. Extensions must not redefine core fields.

Unknown fields are rejected by the v1 core schema. Namespaced extension data is permitted only under `extensions` and is validated by its owning adapter.

## 4. Entity identity, classification, and versions

An entity is identified by `(domain.namespace, model.name, model.version)`. Multiple versions of the same logical entity may appear in one document. Duplicate identity tuples are invalid.

`classification` is explicit and required for every v1 model:

- `db`: implementation is backed by an existing Foundgine database/persistence provider.
- `api`: implementation is backed by an API/integration adapter.

A model must declare exactly one source binding matching its classification: `integration.db` or `integration.api`. A DB and API implementation of the same logical entity are represented as distinct entity versions, not a single ambiguously classified entity. Unsupported kinds fail closed. MCP is a protocol/adapter capability, not a default entity classification.

Version selection is explicit and deterministic. A requested unavailable version is an error. No implicit latest-version or fallback selection is permitted. The selected version must flow into plan identity, cache identity, fingerprints, and execution evidence through existing runtime contracts.

## 5. Semantic model

`properties` define the logical shape. Each property has a name and one v1 scalar type (`string`, `boolean`, `int32`, `int64`, `decimal`, `float32`, `float64`, `uuid`, `date`, `time`, `datetime`, `binary`, `object`, or `array`). `nullable` defaults to `false`. `classification` may label a field `identifier`, `sensitive`, `personal`, `internal`, or `public`; this label is descriptive metadata and does not itself grant or deny access.

Each semantic entity requires one identity property. Resolve it in this order: the sole property marked `classification: identifier`; otherwise a property named `Id` (case-insensitive); otherwise, for a DB binding, the sole logical property mapped to a declared DB key column. Ambiguous or missing identity declarations fail compilation. The resolved property is represented by Foundgine's existing `SemanticFieldIdentity` and stable `FieldId`.

`semantic` may contain a description, aliases, relationships, dimensions, measures, and capabilities. Relationship targets and referenced properties must resolve during semantic validation. `cardinality` is `one` or `many`.

## 6. Source bindings

### DB

`integration.db` requires `connectionRef` and `table`. `schema`, `key`, and `propertyMappings` are optional. `connectionRef` is a stable host configuration reference, not a connection string. Existing persistence providers and mapping contracts remain authoritative.

### API

`integration.api` requires `domainRef` and one or more `endpointRefs`. `authenticationRef` is a reference, not literal credentials or secret-bearing values. API domain and endpoint declarations are adapter-owned; v1 permits them under a namespaced extension such as `extensions.foundgine.http`. Each HTTP domain requires a `baseUrlRef` that points to a host-owned configuration value; it is never a literal URL or secret. This keeps transport-specific details out of the language-neutral semantic core while allowing the HTTP adapter to validate its own endpoint contract.

An endpoint has a stable `id`, HTTP `method` (`GET`, `POST`, `PUT`, `PATCH`, or `DELETE`), relative path template beginning with exactly one `/`, optional string-valued query/header templates, request/response contract references, pagination, timeout, retry, and idempotency configuration. Endpoint IDs are globally unique within the configuration. An operation endpoint must be declared by the selected model's API source binding and belong to that model's API domain.

## 7. Operations and hooks

Operations are semantic capabilities attached to a model. Supported operation types are `read`, `query`, `create`, `update`, `delete`, and `execute`. An operation may reference an endpoint, hook(s), input/output contracts, required claims, timeout, retry, idempotency, and pagination.

Hooks are stable execution bindings. v1 hook types are `api`, `custom`, `workflow`, and `mcp`. A hook must reference the corresponding endpoint, service, or workflow for its type. Cross-reference consistency is a semantic validation responsibility.

The execution order remains the existing Foundgine boundary: resolve intent/operation, authorize using trusted caller context, resolve the requested entity version and normalized operation, construct the existing plan/ExecutionIR, pass provider conformance, execute, validate/map results, and record evidence. A YAML declaration never grants authority.

## 8. Registered services

A service declaration provides a stable `id`, `kind`, `contract`, and `contractVersion`, with optional input/output contract names and capability labels. Supported v1 kinds are `custom-operation`, `transformation`, `integration-adapter`, `security`, and `workflow`.

YAML declares only the service identity and contract. The host application registers the executable C# or Java implementation through its existing DI integration. The implementation class, source code, object instance, and lifetime are not declared in YAML. Missing or incompatible registrations fail activation before the affected operation can execute. Host DI owns construction, scope, disposal, and lifetime.

## 9. Authentication and security

Authentication entries declare `id`, `type`, and `credentialRef`. Supported types are `oauth2`, `bearer`, `api-key`, `host`, and `custom`. `credentialRef` identifies a host-owned secret/configuration resource. It must never contain a token, password, private key, client secret, or other secret material.

Security requirements may be declared per operation through `requiredClaims`, `policyRef`, and `tenantRequired`. These are requirements, not grants. Trusted identity, tenant, roles, claims, warrants, and credentials are supplied by the host/security boundary, never selected by an untrusted agent or YAML document. Authorization must occur before physical execution and remain enforced by the existing Foundgine security infrastructure.

## 10. Execution policies

Durations use a deterministic compact format: integer or decimal followed by `ms`, `s`, `m`, or `h` (for example `250ms`, `30s`, `2m`). Retry policy includes bounded `maxAttempts`, `initialDelay`, `maxDelay`, and optional retryable error identifiers. Pagination supports `offset`, `cursor`, or `page` with bounded page size/page count and adapter-specific cursor fields. Idempotency keys are references to input fields/expressions defined by the adapter contract; they are not arbitrary executable code.

Timeout, retry, pagination, idempotency, cancellation, and error behavior must be normalized deterministically and included in fingerprints whenever they affect execution.

## 11. Mapping and workflows

Mappings have stable IDs, a kind (`property`, `request`, `response`, `cross-entity`, or `transformation`), source and target paths, and an optional registered `transformRef`. Arbitrary code and executable expressions are not permitted in YAML. Cross-entity references and transform service contracts must resolve before activation.

Workflow declarations reference an existing engine (`temporal` or `host`), workflow type, optional input/output contracts, and registered activity services. Temporal remains optional. Workflow history must not contain raw credentials or transient authorization warrants; each activity attempt must establish fresh trusted execution authority.

## 12. Composition and precedence

Composition is an explicit compile-time operation, not an implicit YAML merge. The implementation must preserve source provenance and reject ambiguous duplicate declarations. v1 rules:

1. Entity identity and entity/contract versions cannot be silently overridden.
2. Classification and source binding cannot be changed by environment overlays.
3. Security requirements may be strengthened, never weakened, by an ordinary overlay.
4. Operation, hook, endpoint, service, and authentication IDs are stable; conflicting duplicate IDs fail.
5. Environment-specific infrastructure references (connection refs, base URL refs, credential refs) may be replaced only through an explicit environment binding layer.
6. Every composition result is fully schema-validated and semantically validated again.
7. Fluent/programmatic additions are extensions or registrations; they must not silently redeclare YAML-owned integration semantics.

A future schema version may define richer patch semantics. v1 intentionally does not rely on generic YAML merge-key behavior.

## 13. Canonicalization and fingerprinting

Implementations must canonicalize the normalized semantic configuration, not raw YAML text. YAML key order, comments, whitespace, and equivalent scalar formatting must not change the fingerprint. Execution-affecting values must: entity identity/classification/version, properties, relationships, source binding references, endpoint/operation/hook definitions, service contract identities/versions, mappings, authentication references, security requirements, and execution policies.

C# and Java must use the same canonical field ordering, normalized enum spellings, duration representation, default values, and UTF-8 serialization rules before hashing. The hash algorithm and canonical serialization format must be fixed by the compiler implementation milestone and covered by shared golden fixtures; do not infer that a pre-existing `SemanticVersionSet` hash is automatically equivalent.

## 14. Validation layers

Structural validation uses the shared JSON Schema. Semantic validation then checks, at minimum:

- unique entity identities, property names, relationship names, operation IDs, hook IDs, service IDs, authentication IDs, endpoint IDs, and mapping IDs in their respective scopes;
- classification/source-binding consistency;
- all entity, property, endpoint, operation, hook, workflow, service, authentication, mapping, and contract references resolve;
- relationship target/property compatibility and model version compatibility;
- hook type has exactly the appropriate reference;
- endpoint method/path/parameter contracts are compatible with operation contracts;
- required authentication references exist;
- no inline secret material or executable code is present;
- operation security requirements are not weakened by composition;
- provider/adapter capabilities support the requested execution features.

Structural schema validity does not imply semantic validity, authorization, provider support, or successful execution.

## 15. Cross-language conformance

Both language implementations consume the same fixture files under `src/conformance/configuration`. Tests must assert equivalent parse outcomes, structural validation, semantic validation diagnostics, normalized metadata, version selection, references, and canonical fingerprints. Invalid fixtures must be rejected for the same reason category in both implementations. Runtime/adapter tests are separate from this contract milestone.

## 16. Compatibility and migration

Existing fluent configuration remains supported. During migration, applications may use existing fluent declarations or YAML, but duplicate declarations must be detected and never resolved by accidental registration order. YAML-first integrations should not repeat endpoint, operation, hook, mapping, classification, or security declarations in fluent code. Fluent APIs remain responsible for loading/composition, native model registration where needed, service/adapter/authentication-provider registration, host DI integration, and activation.

No existing runtime behavior changes merely because schema v1 is introduced. The compiler milestone will define explicit coexistence and diagnostics against the current fluent metadata contracts.

## Implementation status

The current parser/validation/canonicalization milestone is documented in [YAML Configuration v1 — Compiler Front End](yaml-configuration-v1-implementation.md). It is not yet an integration activation or runtime execution implementation.


## Mapping and security boundary

Mapping declarations compile into provider-neutral integration metadata. Duplicate mapping identities and ambiguous property/cross-entity targets are rejected. Transformations are referenced by stable host service IDs; YAML cannot instantiate transformation code. Authentication and required-claim declarations are descriptive requirements, not authority grants. The existing Foundgine authorization path remains authoritative.

Entity aliases may be declared as plain `aliases` or as `aliasWeights` entries with evidence weights from 1–100. The compiler preserves those weights in the ordinary semantic model.
