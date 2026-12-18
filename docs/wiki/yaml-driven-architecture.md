# YAML-driven architecture and cross-source stitching

Foundgine 3.4.7 adds a substantial declarative configuration path for describing integration domains and compiling them into Foundgine's existing semantic and execution architecture. YAML is an authoring format: it does not become a second runtime, semantic engine, registry, dependency-injection container, or authorization system.

The design goal is to let teams describe **what is connected and how it maps** in a versioned, reviewable document while keeping implementation types, credentials, identity, policy, and execution authority inside the host application.

## Where YAML fits

YAML complements the language-idiomatic fluent APIs; it does not make them obsolete. Use fluent configuration when application code is the natural place to compose the model. Use the YAML contract when integration topology and cross-domain mappings benefit from declarative, version-controlled configuration. Both paths converge on Foundgine's established semantic metadata and runtime boundaries.

```text
YAML document
    │
    ▼
Parse + schema/semantic validation
    │
    ▼
Canonical normalization + SHA-256 fingerprint
    │
    ▼
Explicit model-version selection + activation plan
    │
    ▼
Semantic model + integration metadata
    │
    ▼
Host-owned bindings + authorization adapter
    │
    ▼
Existing Foundgine execution lifecycle and providers
```

The runtime consumes normalized metadata. It does not interpret arbitrary YAML as executable instructions on each request.

## What the contract describes

The v1 contract is language-neutral and has a shared JSON Schema at `src/conformance/configuration/schema/foundgine.schema.json`.

- **Domain identity and versioning:** an integration domain has a stable name, namespace, and version.
- **Model declarations:** entities have explicit model versions and can identify a separate contract version.
- **Sources:** DB-backed and API-backed source declarations are normalized into integration metadata.
- **Operations:** stable operation IDs and required-claim declarations describe host operations without granting those claims.
- **Services and hooks:** stable references identify host-owned contracts; YAML does not instantiate implementation classes.
- **Mappings:** property, request, response, cross-entity, and transformation declarations are retained as immutable metadata.
- **Relationships:** declared links can be used to stitch separately retrieved segments into a semantic result.
- **Authentication references:** configuration refers to host-managed authentication identities, never inline secrets.

`schemaVersion`, domain version, model version, and contract version are distinct. A selected model version is explicit: the compiler does not silently fall back to a different or latest implementation.

## Compiler and normalization

C# and Java each provide a `FoundgineYamlConfigurationCompiler` in Runtime. The front end parses one YAML document, rejects duplicate keys and invalid roots, validates structural and semantic references, rejects inline credential material, applies documented defaults, and produces normalized data, canonical JSON, and a SHA-256 fingerprint.

Canonicalization sorts object keys recursively while preserving array order. This makes irrelevant YAML key ordering and comments independent of the execution-affecting normalized configuration fingerprint. Shared conformance fixtures and golden fingerprints are used to detect drift between the C# and Java implementations.

The selected model versions can be materialized into the ordinary frozen Foundgine semantic model. DB/API source descriptors and mappings are projected into the existing Core `IntegrationMetadata` contract and registered with the existing `MetadataRegistry`; the YAML path does not introduce a parallel registry.

## Host-owned authority and services

The host application remains responsible for:

- trusted identity, tenant context, authorization policy, and security warrants;
- credentials, secret stores, base URLs, HTTP clients, and service construction;
- dependency-injection containers and implementation types;
- authorization adapters that delegate to the application's existing Foundgine authorization path;
- provider execution and the established evidence/result lifecycle.

YAML contains stable IDs and contract versions, not CLR/Java implementation type names or secret values. A `requiredClaims` declaration is metadata for the host authorization adapter; it is not itself a grant of authority. Missing or mismatched host bindings fail closed. Operation authorization occurs before handler resolution and before handler side effects.

## Cross-source stitching

The 3.4.7 stitching foundation makes it possible to retrieve a parent segment and a related child segment through separate `IFoundgineExecutor` instances, then attach the child rows to the parent through a declared semantic relationship.

The current implementation includes:

1. **Value conversion** to compare join keys using declared semantic property types.
2. **Adapter context** for host-owned credentials and narrowly forwarded claims.
3. **Read-only HTTP API source** for declared GET operations, with host-supplied JSON decoding.
4. **Relationship stitcher** that attaches children to parents and returns an empty child collection where no match exists.
5. **Stitched executor** that runs parent and child segments separately and combines their projected rows.

### Security and resource bounds

Stitching is deliberately not a way to widen access. The parent and child requests each require a host-owned security context, and the child warrant identity must differ from the parent's because a warrant is consumed once per engine execution. Distinct join keys are bounded by a configurable positive limit (default **10,000**); exceeding it fails closed before child execution. The child request factory receives an immutable snapshot of join keys. If the parent produces no join keys, the child segment is not executed. Ambiguous relationship targets that resolve to multiple model versions fail closed.

The API source is read-only: only GET is executable there. Writes belong to the controlled operation/mutation lifecycle, not to an arbitrary YAML-described HTTP call.

## C# and Java implementation locations

| Capability | C# | Java |
|---|---|---|
| YAML compiler and runtime configuration | `src/csharp/Foundgine.Runtime/Configuration/` | `src/java/foundgine-runtime/.../configuration/` |
| Shared contract and fixtures | `src/conformance/configuration/` | Same shared fixtures |
| Stitched executor tests | `src/csharp/tests/Foundgine.Configuration.Tests/` | `src/java/foundgine-runtime/src/test/.../configuration/` |

The intent is architectural parity, with idiomatic language-specific APIs. Check the implementation map and source tests for exact provider and adapter coverage rather than assuming every host integration is interchangeable.

## YAML-first sample adoption in 3.4.7

The YAML path is now used by both Advanced Supply Chain samples and by the enterprise CRM/ERP example:

| Sample | YAML document | What YAML owns | What remains host/fluent-owned |
|---|---|---|---|
| Advanced Supply Chain — C# | `codegen/input/supply-chain/definitions/advanced.yaml` | Weighted entity and relationship aliases, direct semantic relationships, Product v1/v2 aliases, explicit join keys and DB source descriptors | CLR value-object identity bindings, dimensions, field aliases, constraints, capabilities, logical traversals, authorization, physical persistence mappings and identity maps |
| Advanced Supply Chain — Java | Same canonical shared YAML file, mapped by Maven into `/foundgine/advanced.yaml` | Explicit Product version selection; Java persistence mappings are checked against the same 17 YAML table declarations | Dimensions, event markers, field constraints/capabilities, tenant/role authorization, JPA mappings, identity maps and physical connections |
| Enterprise CRM | `src/enterprise/crm/src/Crm.Api/Configuration/crm.yaml` (+ `crm/` includes) | CRM weighted entity aliases, direct relationships, join keys and SQL Server source descriptors | CRM tenant/role policy, EF Core mapping, constraints/indexes, host identity and business transactions |
| Enterprise ERP | `src/enterprise/erp/src/main/resources/foundgine/erp.yaml` (+ `erp/` includes) | ERP weighted entity aliases, direct relationships, join keys and PostgreSQL source descriptors | ERP tenant/role policy, JPA/Flyway mapping, host identity and transaction-owning services |
| Enterprise Temporal workflow projection | References the C# Advanced sample project directly; there is no enterprise copy of the Supply Chain model or YAML | Same Supply Chain weighted aliases, relationships, Product v1/v2 contract and DB source descriptors | Workflow-specific `DomainTopology`, role projection and Temporal activity execution remain separate |

Each host compiles its YAML document during Foundgine model construction, materializes a semantic overlay, compiles the provider-neutral DB integration plan into Core `IntegrationMetadata`, and registers both in the existing `MetadataRegistry` through the fluent model builder. Product v1/v2 selection is explicit. The two enterprise YAML documents remain separate bounded-context contracts; the Temporal workflow projection reuses the Supply Chain contract but produces its own workflow metadata. None of these paths merge CRM and ERP metadata, databases, identities or authorization contexts.

The DB source descriptors and relationship join keys are registered as provider-neutral integration metadata and validate/describe the source inventory. Join-key-only properties can be marked `semantic: false` so they do not replace host-discovered field capabilities or authorization refinements. They do not replace the actual EF Core/JPA provider configuration, resolve a live database connection on their own, or create a second persistence runtime. Likewise, YAML does not own tenant/role grants, Keycloak identity, Temporal workflows, EF/JPA constraints or transaction boundaries. These remain in their existing host and fluent configuration paths.

The shared YAML pipeline preflight now schema-validates the canonical Advanced Supply Chain contract and the two enterprise CRM/ERP documents in addition to the shared conformance fixtures. Runtime sample tests verify YAML semantic overlay composition, Product version aliases and the selected DB integration plan. Real host/provider builds and live CRM/ERP integration runs remain separate verification gates.

## Current boundaries and remaining proof

The 3.4.7 implementation establishes the compiler, semantic materialization, integration metadata, host-binding preflight, authorized operation-dispatch seam, mapping metadata, HTTP GET source, and stitching foundation. It is important not to overstate this as a universal YAML-driven integration engine:

- A proof against a real `FoundgineEngine` for the complete stitched path remains outstanding; current stitching executor tests use fake per-segment executors.
- The stitching sample's golden fingerprints must be generated by the real compiler before it is added to the fixture manifest.
- Executing non-GET endpoints and invoking hooks through the HTTP source are not part of the read-only source implementation; writes use controlled operations.
- Full CRM/ERP host adapters and evidence parity depend on the concrete host services, authorization adapters, and provider implementations.

These boundaries are intentional: declarative configuration describes integration structure, while the application retains control over authority and side effects.

## Related documentation

- [YAML v1 contract](../architecture/yaml-configuration-v1.md)
- [Compiler and implementation phases](../architecture/yaml-configuration-v1-implementation.md)
- [Fluent configuration](fluent-configuration.md)
- [Authorization and warrants](authorization-security.md)
- [Planning and execution](planning-execution.md)
- [Cross-language implementation map](implementation-map.md)

## Repeatable cross-language test pipeline

The YAML implementation now has a dedicated CI workflow: `.github/workflows/yaml-configuration-pipeline.yml`. It runs the shared schema/fixture preflight, then the C# `.NET 10` configuration suite and Java `27` runtime YAML suite. It verifies that each expected YAML test class produced an executed test report, so a green job cannot be produced by silently selecting zero tests. The same pipeline can be run locally with `tools/yaml-pipeline/run.ps1` (PowerShell) or `tools/yaml-pipeline/run.sh` (Linux/WSL/macOS).

The gate covers parsing and duplicate-key rejection, schema and semantic fixture acceptance/rejection, canonical fingerprint behavior, explicit model-version selection, semantic compilation and metadata registration, mapping validation/projection, host-owned service and credential bindings, claim forwarding, authorization-before-dispatch, read-only HTTP GET behavior, value conversion, relationship stitching, separate segment warrants, join-key limits and the multi-source API/DB stitching sample.

A green result is evidence for these automated suites, not a blanket claim that every possible host integration is production-certified. In particular, the current multi-source test uses fake segment executors around a loopback HTTP source. A real `FoundgineEngine` execution, live DB provider, host DI/credential registration and non-GET write endpoint integration remain separate consumer/host integration gates.

## Used by the samples

Both C# and Java Advanced Supply Chain models now compose weighted YAML aliases, semantic relationships and explicit join-key contracts into their existing metadata pipeline. The enterprise CRM and ERP hosts each compile their own bounded-context YAML contract; the Temporal workflow projection reuses the canonical Supply Chain YAML resource and derives workflow links from registered integration join keys. CRM and ERP retain separate databases, authorization policies and Temporal orchestration.

**Why this matters:** integration structure becomes declarative and reviewable without turning configuration into authority. YAML complements fluent configuration; it does not replace it.

(This text was previously shown in full on the home page, which now carries a shorter version.)
