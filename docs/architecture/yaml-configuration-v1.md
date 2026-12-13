# Foundgine YAML Configuration Contract — v1

**Status:** Shared contract for C# and Java implementation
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
| `models[].version` | Version of a model contract | Required; with `name` it forms the model identity `Name@version`. Never silently fall back. |
| `models[].contractVersion` | Version of the entity's public shape | Optional; when omitted, it is treated as the entity `version` for compatibility. |

Foundgine's semantic metadata fingerprint is not a version field. It is derived from canonicalized, execution-affecting normalized configuration.

## 3. Top-level document

Required fields:

- `schemaVersion`: `1`.
- `domain`: `name`, `namespace`, and `version`.
- `models`: one or more pure model contracts.
- `integrations`: one or more integrations; every model needs at least one.

Optional collections:

- `services`: stable references to host-registered executable implementations.
- `authentication`: credential/provider references; never secret values.
- `workflows`: references to workflow engines and workflow types.
- `mappings`: declarative mapping references.
- `assets`: host-owned database references.
- `authorization`: an optional host-owned authorization declaration (actor claim bindings, default-deny role grants, row filters, claim scopes, field/relationship grants and capability evidence).
- `extensions`: namespaced adapter-owned configuration. Extensions must not redefine core fields.

`include` merges list sections (`models`, `integrations`, `services`, `authentication`, `workflows`, `mappings`, `assets`) in file order; order is part of the fingerprint. A single `authorization` mapping may also be supplied by an include; duplicate authorization declarations are rejected. Unknown fields are rejected by the core schema. Namespaced extension data is permitted only under `extensions` and is validated by its owning adapter.

## 4. Models are contracts; integrations bind them

The dependency points one way: an integration references a model; a model never references, names or contains an integration.

A **model** holds only what is true regardless of how it is executed: `name`, `version`, `contractVersion`, `description`, `properties`, `semantic` (aliases, dimensions, measures, relationships and their join properties), `security`, and `operations` (`id`, `type`, `inputContract`, `outputContract`, `requiredClaims`). Execution configuration (source, hooks, execution policy) is not part of a model; it belongs to an integration. Unknown model fields are rejected.

A model is identified by `(domain.namespace, model.name, model.version)`. Duplicate identities are invalid. Version selection is explicit and deterministic; a requested unavailable version is an error. No implicit latest-version or fallback selection is permitted. The selected version flows into plan identity, cache identity, fingerprints and execution evidence.

An **integration** has a unique `id`, a `kind` (`db`, `api` or `workflow`), a `model` reference `Name@version`, and exactly one payload block named after its kind. It owns every provider detail: the source block, `hooks`, and `operations`, a map from a model operation id to that integration's execution policy. A DB binding and a workflow binding of the same model have different timeouts and retries because the policy belongs to the binding.

Rules, enforced by schema and semantic validation:

1. `model` must resolve to a declared model identity; every model has at least one integration.
2. A model has at most one integration per kind and at most one data-source (`db` or `api`) integration.
3. The payload block must match `kind`; any other payload block is invalid.
4. Keys of `operations` must be operations the referenced model declares; `endpointRef` and `hookRefs` must resolve inside the integration.
5. Integration ids are unique.

**Open intent.** Integrations never expose routes of their own. A domain API exposes the open intent entry; an intent resolves to model operations, and only then to the bound integration. Per-entity or per-process endpoints are not part of this contract.

## 5. Semantic model

`properties` define the logical shape. Each property has a name and one scalar type (`string`, `boolean`, `int32`, `int64`, `decimal`, `float32`, `float64`, `uuid`, `date`, `time`, `datetime`, `binary`, `object`, or `array`). `nullable` defaults to `false`. `classification` may label a field `identifier`, `sensitive`, `personal`, `internal`, or `public`; this label is descriptive metadata and does not itself grant or deny access.

Each semantic entity requires one identity property. Resolve it in this order: the sole property marked `classification: identifier`; otherwise a property named `Id` (case-insensitive); otherwise, for a DB integration, the sole logical property mapped to a declared DB key column. Ambiguous or missing identity declarations fail compilation. The resolved property is represented by Foundgine's existing `SemanticFieldIdentity` and stable `FieldId`.

`semantic` may contain a description, aliases, relationships, dimensions, dimension-name mappings, measures, capabilities, field naming (`AsDeclared` or `PascalCase`), a minimum alias evidence weight, and an event marker with an optional `occurredAt` property. A property may declare `required`, field aliases (plain `aliases` or weighted `aliasWeights`), field capabilities (including `Default`), and provider-neutral constraints (`pattern`, `range`, `temporal`, `currency`, `countryCode`). Required reference fields are represented as non-null semantic fields. Relationship targets and referenced properties must resolve during semantic validation. `cardinality` is `one` or `many`.

## 6. Integration kinds

### db

`db` requires `connectionRef` and `table`. `schema`, `key`, and `propertyMappings` (model property to column) are optional. `connectionRef` is a stable host configuration reference, not a connection string, and must name a declared asset once any asset is declared. Existing persistence providers and mapping contracts remain authoritative.

### api

`api` requires `domainRef` and one or more `endpointRefs`. `authenticationRef` is a reference, not literal credentials. API domain and endpoint declarations are adapter-owned and live under `extensions.foundgine.http`. Each HTTP domain requires a `baseUrlRef` that points to a host-owned configuration value; it is never a literal URL or secret. An endpoint has a stable `id`, HTTP `method` (`GET`, `POST`, `PUT`, `PATCH`, or `DELETE`), a relative path template beginning with exactly one `/`, optional string-valued query/header templates, request/response contract references, pagination, timeout, retry, and idempotency configuration. Endpoint ids are globally unique, and an endpoint used by an integration must belong to that integration's domain.

### Federation declarations

Cross-domain ownership and identity stitching are declared in the application configuration under `extensions.foundgine.federation`. The extension is provider-neutral: it declares domain ids and the model versions each domain owns, canonical identities and their domain/model/version/property anchors, and cross-domain relationships. It contains no endpoint URLs, credentials, runtime instances, caller tokens, or application workflow implementation.

The generic Runtime federation compiler consumes the already compiled YAML v1 document and produces a fingerprinted `FoundgineYamlFederationPlan`. It validates that every model version has exactly one owner, every identity anchor points to a property on a model owned by that domain, every identity has an anchor in its owner domain and spans at least two domains, and every relationship target is owned by its declared domain. Federation declarations are part of the same root configuration fingerprint. Domain vocabulary and model contracts remain in their owning included files; host adapters remain host-owned.

The shared conformance fixture `configuration/valid/federation.yaml` is the minimal cross-language example. C# and Java expose equivalent `FoundgineYamlFederationCompiler` and plan contracts. Federation workflows may also be declared in this extension: their intent, subject, participating domains, execution policy and output projection compile into provider-neutral workflow requirements. The existing Temporal extension remains responsible for durable execution; the federation compiler does not implement workflow activities.


### workflow

`workflow` requires `workflowRef` (a declared `workflows[]` id) and `taskQueue`. Its operations use workflow bindings: `workflowType`, `input`, `result` and `signals` map model fields to workflow payloads, plus `timeout` and `retry`. The task queue comes from the binding, not from deployment topology.

## 7. Operations and hooks

A model declares operations: semantic capabilities of type `read`, `query`, `create`, `update`, `delete`, or `execute`, with contracts and required claims. An integration declares how it executes each one through `operations.<id>`: endpoint, hooks, timeout, retry, idempotency and pagination (workflow bindings use the workflow fields above).

Hooks live in the integration. Types are `api`, `custom`, `workflow`, and `mcp`. A `custom` hook requires `serviceRef` and must not use `endpointRef`; every endpoint, service and workflow a hook references must resolve.

The execution order remains the existing Foundgine boundary: resolve intent/operation, authorize using trusted caller context, resolve the requested model version and the bound integration, construct the existing plan/ExecutionIR, pass provider conformance, execute, validate/map results, and record evidence. Evidence names the integration kind and id next to the model's contract fingerprint. A YAML declaration never grants authority.

## 8. Registered services

A service declaration provides a stable `id`, `kind`, `contract`, and `contractVersion`, with optional input/output contract names and capability labels. Supported kinds are `custom-operation`, `transformation`, `integration-adapter`, `security`, and `workflow`.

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

Composition is an explicit compile-time operation, not an implicit YAML merge. The implementation must preserve source provenance and reject ambiguous duplicate declarations. rules:

1. Model identity and model/contract versions cannot be silently overridden.
2. An integration's kind and model reference cannot be changed by environment overlays.
3. Security requirements may be strengthened, never weakened, by an ordinary overlay.
4. Operation, hook, endpoint, service, and authentication IDs are stable; conflicting duplicate IDs fail.
5. Environment-specific infrastructure references (connection refs, base URL refs, credential refs) may be replaced only through an explicit environment binding layer.
6. Every composition result is fully schema-validated and semantically validated again.
7. Fluent/programmatic additions are extensions or registrations; they must not silently redeclare YAML-owned integration semantics.

A future schema version may define richer patch semantics. v1 intentionally does not rely on generic YAML merge-key behavior.

## 13. Canonicalization and fingerprinting

Implementations must canonicalize the normalized semantic configuration, not raw YAML text. YAML key order, comments, whitespace, and equivalent scalar formatting must not change the fingerprint. Execution-affecting values must: model identity/version, properties, relationships, integrations (kind, model reference, source block, hooks, operation policies), endpoint/operation definitions, service contract identities/versions, mappings, authentication references, security requirements, and execution policies.

C# and Java must use the same canonical field ordering, normalized enum spellings, duration representation, default values, and UTF-8 serialization rules before hashing. The hash algorithm and canonical serialization format must be fixed by the compiler implementation milestone and covered by shared golden fixtures; do not infer that a pre-existing `SemanticVersionSet` hash is automatically equivalent.

## 14. Validation layers

Structural validation uses the shared JSON Schema. Semantic validation then checks, at minimum:

- unique entity identities, property names, relationship names, operation IDs, hook IDs, service IDs, authentication IDs, endpoint IDs, and mapping IDs in their respective scopes;
- integration/model consistency (rules in section 4);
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

## 16. Fluent configuration

Existing fluent configuration remains supported. Applications may use fluent declarations or YAML, but duplicate declarations must be detected and never resolved by accidental registration order. YAML-first integrations should not repeat endpoint, operation, hook, mapping, or security declarations in fluent code. Fluent APIs remain responsible for loading/composition, native model registration where needed, service/adapter/authentication-provider registration, host DI integration, and activation.

## Implementation status

The schema, fixtures, samples, enterprise generator and the Python reference (`tools/yaml-pipeline/yaml_contract.py`) implement this contract. The C# and Java compilers implement it in source (models are pure contracts, integrations are a separate list); `IMPLEMENTATION-PLAN-yaml-v1-core.md` records what has and has not been verified for each.

## Mapping and security boundary

Mapping declarations compile into provider-neutral integration metadata. Duplicate mapping identities and ambiguous property/cross-entity targets are rejected. Transformations are referenced by stable host service IDs; YAML cannot instantiate transformation code. Authentication and required-claim declarations are descriptive requirements, not authority grants. The optional `authorization` section is a host-owned policy declaration: a host must validate and compile it into the existing Foundgine authorization path. Merely loading YAML never creates an authenticated actor or grants authority. The Advanced C# sample generates its fluent authorization adapter from `codegen/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml`; its model-to-entity connection authorization and trusted identity projection remain host-owned.

Entity aliases may be declared as plain `aliases` or as `aliasWeights` entries with evidence weights from 1–100. The compiler preserves those weights in the ordinary semantic model.
