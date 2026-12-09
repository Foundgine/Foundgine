# Implementation plan: YAML v1 contract in the C# and Java cores

Status: checkpoint 5. **C# done and verified offline. Java patched and type-checked against stubs only; no Java test has run.**
Contract sources of truth: `docs/architecture/yaml-configuration-v1.md`, `src/conformance/configuration/schema/foundgine.schema.json`,
`tools/yaml-pipeline/yaml_contract.py`, `src/conformance/configuration/fixture-manifest.json`.

## 1. Problem
The enterprise CRM/ERP YAML (and the Advanced Supply Chain sample) use the v1 shape: pure `models[]` plus a top-level `integrations[]`
list, with `include:` merging both. The C# and Java compilers in this snapshot still required `models[].classification` and a nested
`models[].integration`, rejected `integrations`, and did not merge it from includes. Baseline result (C# harness): 0/6 valid shared
fixtures and 0/3 roots compiled.

## 2. Design
- Keep the normalized document in the v1 shape, so the canonical JSON and SHA-256 fingerprint equal the Python reference and the golden values.
- Do not translate back to the old nested shape. Downstream stages read the integration bound to a model through two helpers:
  `IntegrationsOf(root, name, version)` and `DataSourceIntegration(root, name, version)` (the db or api integration).
- Public record shapes are unchanged. `ModelBinding.Classification` is derived from the data-source integration kind ("workflow" if none).

## 3. C# changes (done)
| File | Change |
|---|---|
| `FoundgineYamlIncludeResolver.cs` | `integrations` added to merged list sections |
| `FoundgineYamlConfigurationCompiler.cs` | Root key allowed; models lose `classification`/`integration`/`hooks`; new `ValidateIntegrations` (kind/payload match, `Name@version` ref, unique ids and id pattern, db/api/workflow payload rules, hooks, per-operation policy, one integration per kind, one data source per model); assets checked via `integrations[].db.connectionRef`; unknown-field and required-structure checks updated; activation plan bindings and hooks derived from integrations; new duplicate-operation-id check |
| `FoundgineYamlIntegrationCompiler.cs` | Operation endpoint, hookRefs, timeout, idempotencyKey and retry read from the data-source integration's `operations` map; contracts and claims still from the model |
| `tests/.../FoundgineYamlConfigurationCompilerTests.cs`, `FoundgineYamlIncludeTests.cs` | Nine inline old-shape snippets converted to v1 |

## 4. Java changes (done, not run)
Files in `src/java/foundgine-runtime/src/main/java/com/foundgine/runtime/configuration/`:
| File | Change |
|---|---|
| `FoundgineYamlIncludeResolver.java` | `integrations` added to list sections |
| `FoundgineYamlConfigurationCompiler.java` | Same edits as C#: `createActivationPlan` (binding and hooks from integrations), `validate` (model loop reduced to contract checks plus duplicate operation ids), new `validateIntegrations`, `validateAssets`, `validateRequiredStructure`, `validateUnknownFields`; helpers `integrationsOf` / `dataSourceIntegration` |
| `FoundgineYamlIntegrationCompiler.java` | Operation endpoint, hookRefs, timeout, idempotencyKey and retry read from the data-source integration's `operations` map |
| `src/test/.../FoundgineYamlConfigurationCompilerTest.java` | Five old-shape inline snippets and the fingerprint pair converted to v1 (same YAML as the C# conversion); the shared invalid-fixture list is unchanged |

## 5. Verification
Done (C#, offline harness on .NET 8: Foundgine.Core + Runtime + YamlDotNet 16.3.0 built from source; two stubs; no xunit):
- 6/6 valid fixtures match golden fingerprints; 14/14 invalid fixtures rejected.
- Sample, CRM, ERP root fingerprints equal the Python reference (391b83d1..., 66f02508..., f2b524d8...).
- 14 smoke checks: activation plan, integration plan/metadata, semantic model, version selection, stitching, split fixture, assets, converted snippets.
Java (this checkpoint): the three patched main files compile (javac 21, `-Xlint:all`) against hand-written stubs of the Jackson API (JsonNode, ObjectNode, ArrayNode, ObjectMapper and friends), with Core and Runtime sources on the sourcepath. The stubs have no behaviour, so this checks types and syntax only. The converted test snippets were run through the Python reference: the fingerprint pair matches (`203b87b4...`) and the bad asset reference is reported with the same wording as the Java compiler. The relationship-type and alias-weight negative cases rely on Java checks that the Python reference does not implement, so they were not exercised.
Not done: Java run of any kind (real Jackson 2.14, JUnit, Maven), real xunit and Maven suites, .NET 10 / JDK 27 builds, any Java run, CRM/ERP host tests, loading through `CompileEmbedded` / `compileResource`.

Real test runs (reported from your machine at checkpoint 4): `dotnet test` and `mvn test` ran; the compilers behaved correctly and every failure was in the tests themselves. Actual fingerprints equalled the fixture manifest, so the hard-coded expectations were stale. Fixed at checkpoint 5:
- fingerprint constants in both suites now come from `fixture-manifest.json`;
- the invalid-fixture lists are the manifest's 14 fixtures (`missing-classification.yaml` no longer exists);
- the two tests that edit `valid/customer-integration.yaml` as text now match its normalized layout (sequences at the key's column, `services` items at column 0).
Checkpoint 5 has not been re-run: the Java edit is only syntax-checked, the C# edit not built. Other modules were skipped by Maven after the runtime failure and are unverified.

## 6. Known behaviours and limits
- Workflow-kind integrations are validated but not included in the db/api integration plan (no sample uses them).
- Id patterns are enforced only for integration ids and model references, not for pre-existing id fields.
- Python `yaml_contract.py` is the reference for fingerprints; any change to normalization must change it and the manifest together.

## 7. Remaining steps
Run `mvn test` (JDK 27) for foundgine-runtime and `dotnet test` (.NET 10) locally; fix whatever the real Jackson and test runs show, since the Java side has not executed. Then regenerate the index if files changed (`python tools/generate-repo-index.py`).
