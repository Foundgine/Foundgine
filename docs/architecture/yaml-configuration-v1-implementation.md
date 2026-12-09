# YAML Configuration v1 — Compiler Front End

**Status:** Phase 4 implementation (parse, validate, normalize, plan, semantic-model materialization)
**Contract:** [`yaml-configuration-v1.md`](yaml-configuration-v1.md)
**Shared fixtures:** `src/conformance/configuration/`

## Implementations

| Language | API | Module |
|---|---|---|
| .NET | `FoundgineYamlConfigurationCompiler.Compile(string)` | `Foundgine.Runtime` |
| Java | `FoundgineYamlConfigurationCompiler.compile(String)` | `foundgine-runtime` |

The compilers are in Runtime, not Core. Core remains independent of YAML parser libraries and transport-specific configuration formats.

## Compilation stages

1. Parse exactly one YAML document.
2. Reject duplicate mapping keys and non-mapping document roots.
3. Validate the v1 top-level and nested field structure.
4. Validate semantic references and source-classification consistency.
5. Reject inline credential material and unresolved host-owned references.
6. Normalize declared defaults (`properties[].nullable = false`; `models[].contractVersion = models[].version` when omitted).
7. Sort object keys recursively while preserving array order, serialize compact UTF-8 JSON, and calculate SHA-256.

The result contains the normalized document, canonical JSON, and lowercase hexadecimal fingerprint.

## Shared conformance

The C# and Java tests consume the same files in `src/conformance/configuration/`. They cover all six valid fixtures, all ten invalid fixtures, canonical key-order/comment independence, and six shared golden fingerprints recorded in `fixture-manifest.json`.

The JSON Schema remains the language-neutral structural contract. The runtime front ends implement the v1 structural checks needed for early rejection and the semantic checks that JSON Schema cannot express. The shared fixture suite is the drift detector between the schema and the two implementations.

## Phase 4 — semantic-model materialization

The following APIs compile the selected model versions into Foundgine's ordinary frozen semantic model:

| Language | API |
|---|---|
| .NET | `FoundgineYamlSemanticModelCompiler.Compile(...)` |
| Java | `FoundgineYamlSemanticModelCompiler.compile(...)` |

The compiler uses the existing model-independent semantic builders. It materializes stable entity and field identities, scalar/object/collection types, explicit nullability, descriptive field classifications, entity aliases, and direct relationships. The required semantic identity field is resolved in this order: the sole `classification: identifier` property; otherwise `Id`; otherwise the sole DB-mapped property matching a declared key column. Ambiguous or missing identities fail compilation.

The result carries the YAML domain release label through `SemanticModel.VersionLabel` / `versionLabel`; the content-derived semantic fingerprint remains independent. `CreateModelCatalog(...)` / `createModelCatalog(...)` uses the existing `FoundgineModelCatalog` and returns a one-release catalog for that compiled YAML document. Applications combining several YAML release documents should pass their compiled models into the existing catalog constructor and choose the default label explicitly.

`RegisterSemanticOverlay(...)` / `registerSemanticOverlay(...)` adds the compiled model to the existing `MetadataRegistry` semantic-overlay collection. Existing `FromMetadata()` / `fromMetadata()` then applies the overlay during semantic discovery. This keeps YAML and fluent configuration on the same `SemanticModel` and `MetadataRegistry` path; it does not add a YAML-specific registry.

Field `classification` values are preserved on `SemanticField` as descriptive metadata and are included in the semantic contract fingerprint when present. They are not authorization decisions. Trusted caller identity, policy evaluation, and execution authorization remain host/runtime responsibilities.

## Remaining activation boundary

Semantic-model materialization is not full integration activation. DB connection references, HTTP adapters/endpoints, authentication providers, operations, hooks, workflow registrations, and custom service implementations remain requirements in the normalized YAML and activation plan; this phase does not instantiate or execute them. Hosts must resolve and validate those references through their existing DI/provider/security integration before execution.

The implementation must preserve these constraints:

- one semantic representation (`SemanticModel`) and the existing `MetadataRegistry` / `FoundgineModelCatalog`;
- explicit model-version selection, with no implicit latest-version fallback;
- host-owned DI and service lifetimes;
- authorization based on trusted caller context, never YAML declarations;
- no YAML parsing in the execution hot path;
- C# and Java produce equivalent normalized descriptors, semantic identities, and semantic fingerprints.

Do not treat a successful `Compile` call as proof that a host has registered the referenced database connection, HTTP adapter, authentication provider, custom service, workflow, or policy. Host activation must validate those registrations before execution.

## Build and test commands

From the repository root:

```powershell
dotnet test src/csharp/tests/Foundgine.Configuration.Tests/Foundgine.Configuration.Tests.csproj
mvn -f src/java/pom.xml -pl foundgine-runtime -am test
```

Both commands require the respective SDK/toolchain and package restore access.

## Phase 3B — host activation planning

`FoundgineYamlConfigurationCompiler.CreateActivationPlan(...)` (.NET) and
`FoundgineYamlConfigurationCompiler.createActivationPlan(...)` (Java) convert a
validated configuration into a host-neutral activation plan.

The plan contains:

- one selected version for each logical model name;
- the selected model's DB or API source binding;
- host service requirements (stable service ID and contract version);
- host-owned authentication credential references; and
- declared HTTP endpoint requirements.

If a logical model has more than one declared version, callers must select one
explicitly by model name. A single-version model can be selected implicitly.
Unknown model selections and unknown version labels fail rather than silently
falling back. This is necessary because `MetadataRegistry` indexes an entity by
stable `EntityId`; multiple releases of one logical entity must not be inserted
into the same registry as if they were distinct concurrent entities.

The activation plan is declarative. It does not resolve credentials, instantiate
services, open connections, issue HTTP requests, or grant authorization. The host
must resolve service IDs and connection/credential references from its own
registrations. Provider conformance and authorization remain enforced by the
existing Foundgine runtime boundary.

**Phase 3B boundary:** the activation plan remains declarative. It does not
resolve or instantiate source adapters, credentials, services, hooks, or
workflows. Phase 4 now materializes the selected semantic topology and registers
it through the existing metadata overlay/catalog contracts; it does not imply
that those external integration requirements have been activated.

## Phase 4 tests

The configuration tests now also verify that both language compilers materialize the shared Customer fixture as a frozen semantic model, preserve aliases, relationships, nullability and descriptive field classification, require explicit selection for the multi-version Customer fixture, register through the existing metadata overlay collection, and expose the model through the existing versioned catalog.

## Phase 5 — Declarative DB and API integration compilation

The runtime now exposes `FoundgineYamlIntegrationCompiler` in both .NET and Java. It compiles the explicitly selected model versions into a host-neutral `FoundgineYamlIntegrationPlan` containing:

- DB source bindings (`connectionRef`, schema, table, key and property mappings).
- HTTP API domains (`baseUrlRef`, authentication reference and endpoint definitions).
- HTTP endpoint method/path, query/header templates, request/response contract references, timeout, retry and idempotency metadata.
- Model operations, endpoint/hook references, input/output contracts and required claims.

The integration plan contains references, not resolved secrets or live clients. The host remains responsible for resolving `connectionRef`, `baseUrlRef` and credential references from its own configuration and DI environment. Compilation does not open connections or send HTTP requests.

The HTTP extension contract now requires a `baseUrlRef` on each declared domain. Endpoint methods are restricted to GET, POST, PUT, PATCH and DELETE; paths must be relative paths beginning with exactly one `/`; query and header values must be non-empty strings. An operation endpoint must belong to the API domain selected by its model version. These constraints are validated in both language compilers and in the shared JSON Schema.

The integration compiler honours the same explicit model-version selection as the activation and semantic-model compilers. The Customer integration fixture proves a selected API-backed Customer and DB-backed Order are represented together, while the versioned Customer fixture proves v1/v2 select API domains and v3 selects the DB source.

This phase establishes normalized DB/API integration metadata. Physical HTTP dispatch, provider binding, authorization revalidation and evidence production remain in the existing execution lifecycle and are not implemented by this descriptor compiler.

The resulting descriptors are projected into Core's provider-neutral `IntegrationMetadata` contract and registered with the existing `MetadataRegistry` using `FoundgineYamlIntegrationCompiler.RegisterMetadata` / `registerMetadata`, or composed during fluent model construction with `FoundgineModelBuilder.RegisterIntegrationMetadata(...)` / `FoundgineModelRegistrar.integrationMetadata(...)`. The registry stores entries by domain name and domain version and rejects duplicate registrations for the same release. This extends the existing registry; it does not create a parallel runtime registry.


## Phase 6 — host-owned services and hook bindings

Phase 6 adds a preflight binding layer for custom services and hooks in both C# and Java. The activation plan now carries hook requirements for the explicitly selected model versions. `FoundgineYamlHostBindings` accepts host registrations for service contract/version pairs, authentication references, HTTP endpoint identities, hook identities and workflow identities. `Validate` fails closed when a selected requirement is absent or its declared contract/version/type/credential reference differs.

Host service resolution remains host-owned: C# applications can register a resolver that calls `IServiceProvider.GetRequiredService<T>()`; Java applications can register a resolver backed by their existing `FoundgineServiceRegistry` or framework container. `ResolveService` invokes that resolver only when explicitly requested, and rejects missing resolvers or null results. YAML never names CLR/Java implementation types, creates services, supplies secrets, or configures a new container.

This phase establishes registration and preflight resolution only. It does not yet invoke hooks, execute HTTP endpoints, adapt DB providers, or route calls through the authorization/ExecutionIR/evidence pipeline. Those are Phase 7 runtime execution work.

Host registration shape:

```csharp
var bindings = new FoundgineYamlHostBindings()
    .RegisterService<CustomerEnrichmentService>(
        "customer-enrichment", "custom-operation", "CustomerEnrichment", "v1", serviceProvider)
    .RegisterAuthentication("crm-oauth", "oauth2", "secrets/crm-oauth")
    .RegisterEndpoint("crm", "get-customer")
    .RegisterHook("enrichment-hook");

bindings.Validate(activationPlan);
var enrichment = bindings.ResolveService(
    "customer-enrichment", "custom-operation", "CustomerEnrichment", "v1");
```

Java uses the equivalent `registerService("customer-enrichment", "custom-operation", "CustomerEnrichment", "v1", services, CustomerEnrichmentService.class)` overload. Both APIs keep implementation types and resolver logic in host code; YAML contains only stable IDs and contract versions.

## Phase 7 — authorized operation dispatch bridge

Phase 7 adds a C#/Java-parity operation dispatch bridge over the normalized integration metadata already stored in `MetadataRegistry`:

- `FoundgineYamlOperationExecutor` resolves an operation by exact domain release, model name, model version and operation ID. It does not select an implicit/latest version.
- The executor requires an explicit `IFoundgineYamlOperationAuthorizer` / `FoundgineYamlOperationAuthorizer` supplied by the host. The adapter receives the normalized operation (including its declared `requiredClaims`) and the trusted `SecurityExecutionContext`.
- Authorization runs before handler lookup and before any handler side effect. A denial fails closed; tests assert the handler is not called.
- The host registers a lazy handler resolver by stable operation ID. The resolver is invoked only after authorization, allowing the handler (HTTP adapter or custom service) to be resolved from the application's existing DI container without constructing it for denied calls.
- Handlers return the existing Core `ExecutionResult`; no YAML-specific result type or parallel registry is introduced.

This is deliberately a dispatch seam, not a claim that a new HTTP client or an alternate authorization engine has been implemented. The host authorization adapter must delegate to the application's existing Foundgine authorization path; a permissive adapter would defeat that requirement and must not be used in production. Handler implementations remain responsible for using host-resolved base URLs, credentials and clients, propagating cancellation/timeouts, invoking configured hooks in the existing lifecycle, and returning the appropriate execution evidence. The bridge itself does not parse YAML at execution time, create clients, resolve secrets, or grant authority from `requiredClaims` text.

The first runtime proof now covers exact operation resolution, host authorization before dispatch, denial without side effects, and returning the existing unified `ExecutionResult` in both languages. Full end-to-end CRM HTTP, custom-service DI, hook lifecycle, DB provider execution and evidence parity remain outstanding; they require concrete host adapters and execution tests against the real runtime/provider implementations.


## Phase 8 — semantic mapping and stitching foundation

Phase 8 adds a C#/Java-parity mapping projection to the normalized integration plan and Core `IntegrationMetadata`:

- Property, request, response, cross-entity and transformation mapping declarations are retained as immutable metadata.
- Mapping IDs must be unique. Property and cross-entity targets must be unambiguous; duplicate targets fail compilation rather than silently choosing a source.
- A transformation mapping must reference a declared service ID. The service implementation and invocation remain host-owned and are never instantiated by YAML compilation.
- Mappings are registered alongside DB/API sources and operations in the existing `MetadataRegistry`; the YAML compiler does not create a second mapping registry or execute transformations.
- Existing authentication references on API domains/sources and required operation claims remain metadata requirements only. The Phase 7 host authorization adapter remains the authority boundary; YAML claims never grant permissions.

The mapping records are declarations, not executable transformations by themselves. The remaining activation work is to connect cross-source property conversion and request/response transformations to host-owned providers, then exercise the complete path against real engine/provider implementations. Phase 8 establishes deterministic mapping compilation and conflict rejection; it does not make YAML compilation an execution engine.

## Phase 8b — adapter context, HTTP source and stitched execution

All pieces below exist in both languages (C#: `Foundgine.Runtime/Configuration`, Java: `foundgine-runtime/.../configuration`) and have mirrored tests.

| Piece | Purpose | Key guarantees |
|---|---|---|
| `FoundgineYamlValueConverter` | Converts source values to the declared semantic property types | Fails closed on non-canonical values (for example a non-UUID for a `uuid` property). |
| `FoundgineYamlAdapterContext` + `IFoundgineYamlCredentialProvider` | Resolves the host-owned credential and the claims one segment may forward | Missing required claim, unknown authentication reference or unresolved credential type fails closed. Only required claims propagate. Errors never contain claim values or secrets. |
| `FoundgineYamlHttpApiSource` | Read-only GET source for one declared API domain | Base URL and credential resolved per call; https required except loopback; no embedded URL credentials; redirects never followed; non-2xx fails closed; path and query values percent-encoded; only GET is executable; JSON decoding is host-supplied. |
| `FoundgineYamlRelationshipStitcher` | Attaches child rows to parent rows along one declared relationship | Join keys compared after type conversion; parents with no children get an empty list. |
| `FoundgineYamlStitchedExecutor` | Runs parent and child segments through separate `IFoundgineExecutor` instances and stitches the projected rows | Both parent and child requests must carry host-owned security contexts, and the child warrant identity must differ from the parent's (a warrant is consumed once per engine execution). Distinct join keys are bounded by a configurable positive limit (default 10,000); exceeding it fails closed before child execution. The child request factory receives an immutable snapshot of the join keys. The child segment is not executed when the parent yields no join keys. A relationship target that resolves to several model versions fails closed. The executor never reads data and never widens access. |

Sample configuration: `src/conformance/configuration/stitching/customer-orders.yaml` (Customer from an API source, Order from a DB source, `Customer.Orders` relationship). The tests compile it, read the customer through a loopback HTTP source and stitch fake DB-style orders under separate warrants; the executor tests also cover the parent security requirement and join-key limit.

### Still outstanding

- A proof against a real `FoundgineEngine` (the tests use fake per-segment executors).
- Fingerprints for `stitching/customer-orders.yaml`. It is deliberately **not** in `fixture-manifest.json`, because golden fingerprints must be produced by the real compiler rather than written by hand.
- Executing non-GET endpoints and hooks through the HTTP source (writes belong to operations).

## Phase 9 — cross-language pipeline verification

A dedicated pipeline entry point now connects the shared contract fixtures to both runtime implementations:

- Contract preflight checks fixture-manifest completeness, duplicate YAML mapping keys, Draft 2020-12 schema expectations, and the API-to-DB stitching fixture.
- The C# job runs the full `Foundgine.Configuration.Tests` project on .NET 10.
- The Java job runs all `FoundgineYaml*Test` runtime test classes on Java 27.
- Report verification fails if any expected YAML test class produces no report or executes zero tests; CI artifacts retain the TRX and Surefire evidence.
- The workflow runs for relevant changes and supports manual dispatch. Local PowerShell and Bash entry points are provided under `tools/yaml-pipeline/`.

This gate makes the implemented YAML capabilities repeatable across both language runtimes. It does not close the real-engine/real-provider integration items listed above; those remain explicitly separate rather than being inferred from fake per-segment stitching tests.


The compiler produces an immutable `FoundgineYamlIntegrationPlan` and can materialize the equivalent Core `IntegrationMetadata` with `CompileMetadata` / `compileMetadata`, or register it directly in an existing `MetadataRegistry` via `RegisterMetadata` / `registerMetadata`. Fluent model hosts can compose that same immutable metadata with `FoundgineModelBuilder.RegisterIntegrationMetadata(...)` (C#) or `FoundgineModelRegistrar.integrationMetadata(...)` (Java); `FoundgineModel.Build()` / `build()` registers it alongside entities, relationships, semantic overlays and authorization metadata. The host resolves connection references, API clients, credentials, and provider execution separately.

### Host CLR identity bindings

The C# semantic-model compiler accepts an optional host property-type map keyed by `Entity.Property`. This lets a language-neutral YAML scalar such as `int32` materialize as an existing CLR value-object identity type (for example `ProductId`) without putting CLR names into YAML or changing the YAML fingerprint. Java samples with native scalar identifiers use the standard type mapping. The host binding must agree with the existing metadata identity field when the semantic overlay is composed.

### Integration-only join properties

A property may set `semantic: false` to remain in the compiled `IntegrationMetadata` contract (including relationship `sourceProperty` / `targetProperty` existence and scalar-type compatibility validation) without creating or replacing a semantic field in the overlay. Identity properties cannot be excluded. This keeps join-key declarations in YAML while preserving host-discovered field capabilities, constraints and authorization refinements.

Relationship declarations may also carry `aliases` or `aliasWeights`, preserving weighted relationship vocabulary alongside weighted entity aliases.
