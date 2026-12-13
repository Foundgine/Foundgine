# Implementation plan: YAML v1 contract in the C# and Java cores

Status: YAML v1 core checkpoint 7; checkpoints 16–20 add generated CRM persistence, ERP JPA mappings, and YAML-generated Advanced Supply Chain semantic/authorization adapters (see the historical checkpoint log in `docs/implementation/archive/OUTSTANDING-WORK-2026-12-11.md` and the current `IMPLEMENTATION-PLAN-enterprise-platform.md`). SDK-dependent application builds remain unverified in the current sandbox. **YAML v1: C# and Java both verified (see section 8). Stitch evidence: library, fixture, both languages and the open-intent workflow done; Temporal workflow tests written but not run (no Temporal SDK offline).**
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

## 6. Stitching evidence (checkpoint 6, in progress)
`foundgine.stitch-evidence.v1`: a hash-chained, value-free event log that a `StitchSession` records as it runs
(`planned`, `issued`, `skipped`, `answered`, `rejected`, `completed`), plus `StitchEvidence.verify` for stored copies.
- Java: `foundgine-workflow/.../StitchEvidence.java`, wired into `StitchSession`; `ConformanceRunner` runs `evidenceCases`
  and `evidenceVerifyCases`. Verified: 80 passed, 0 failed (fixture + both real vocabularies), compiled with JDK 21.
- Independent reference: `src/enterprise/scripts/stitch_evidence_reference.py check` (own canonical JSON, chain, verifier;
  re-derives model, intent, rows and result digests from the stitch cases): 35 checked, 0 failed.
- Fixture: `workflow-stitching.v1.json` gains 12 evidence cases (one per stitch case) and 23 verify cases (tampered logs).
- C#: `Foundgine.Workflow/StitchEvidence.cs`, wired into `StitchSession` (`Evidence` property); the conformance runner runs
  both new case lists. Written to mirror the Java line by line but NOT compiled or run: no .NET SDK in this environment.
  First thing to do with an SDK: `scripts/workflow-conformance.sh` (Java, Python reference, C#, then a diff).
- `scripts/workflow-conformance.sh` now also runs the Python reference. Doc: `src/enterprise/docs/stitch-evidence.md`.

### 6b. Evidence in the Temporal workflows (checkpoint 6, increment 2)
- `CustomerFulfilmentWorkflow` (Java and C#): `stitchEvidence` query; host-side refusals recorded via
  `StitchSession.rejectAnswer` (new public method, both languages); `StitchHooks` gains a `stitch.evidence` hook.
- Bug fixed in both handwritten workflows: when the last answer leaves every remaining child without parent keys, `next()`
  skips them and returns an empty wave with the session complete; the workflows threw `StitchStalled` instead of returning.
  The empty-ERP-customer test (both languages) covers it. The YAML plan path was already correct.
- Workflow tests (Java `CustomerFulfilmentWorkflowTest`, C# `CustomerFulfilmentWorkflowTests`) query and verify the log:
  event order, status, and that no row value, key or tenant appears in it.
- NOT run here: no Temporal SDK jars or .NET SDK offline. The library and fixture remain verified (Java 80/0, Python 35/0).
- Next: evidence for `OpenIntentStitchWorkflow`; a replay test
  (`WorkflowReplayer`) asserting an identical head from a recorded history.

### 6c. Failed reads (checkpoint 6, increment 3)
- New event `failed` {nodeId, errorType}; status order `completed` > `failed` > `rejected` > `running`. `StitchSession.readFailed`
  / `ReadFailed` (Java, C#) records it and makes the session refuse a later answer for that read. Verifier: failed without being
  issued, after being answered, twice; answered after it failed.
- Fixture: 3 evidence cases (denied root read, child read fails, answer for a failed read refused) and 5 verify cases.
  Runners accept `{"nodeId", "fail": "<type>"}` responses. Verified: Java 88/0 (fixture + vocabularies), Python 43/0.
- Workflows (Java, C#) record every failed read of a wave, then fail as before; denied-read tests assert status `failed`,
  `errorType`, and that the failure message is absent. C# adapter gains the missing `using Temporalio.Exceptions;`.
- Still not compiled/run here (no network): C# library and runner, both Temporal adapters and their tests.
- Open: YAML-plan path does not record activity failures; `OpenIntentStitchWorkflow` uses IntentStitcher, not StitchSession.

## 8. Checkpoint 7: real-library verification and open-intent evidence
Verified in a sandbox with real libraries (JDK 21, Jackson 2.14, JUnit 5.10 console launcher, .NET 8 SDK; no Maven run, no NuGet):
- Java `foundgine-runtime`: all 614 main sources compile; 521/521 tests pass, including the YAML v1 compiler, the shared fixtures and the
  stitching E2E. The test resources are `src/conformance/configuration` (as in the POM). `FileMutationExecutionLedgerProcessTest` needs
  a real `java.class.path` (launch with `-cp ... ConsoleLauncher`, not `-jar`).
- C# `Foundgine.Core` + `Foundgine.Runtime` + YamlDotNet 16.3.0 built from source on net8 (shims for DI, `System.Threading.Lock`,
  `Convert.ToHexStringLower`; the repo targets net10): 6/6 valid fixtures match the manifest fingerprints, 14/14 invalid fixtures are
  rejected, CRM `66f02508...` and ERP `f2b524d8...` equal the Python reference. xunit was not run.
- C# `Foundgine.Workflow` (including `StitchEvidence.cs`) builds with no errors or warnings. The C# conformance runner and the Java runner print
  identical output: 88 passed, 0 failed, 43 evidence cases checked.
- New: `IntentStitchEvidence` (`foundgine.intent-stitch-evidence.v1`) for `OpenIntentStitchWorkflow`, a `stitchEvidence` query, and tests.
  `IntentStitchEvidenceTest` (14 tests, pure) ran and passes. The workflow and its test (evidence for success, denial, rejection, empty fan-out,
  and a `WorkflowReplayer` replay that compares the replayed head with the original) were only type-checked against hand-written Temporal stubs.
Still not run: the real xunit and Maven suites, .NET 10 / JDK 27, anything needing the Temporal SDKs (all workflow tests), CRM/ERP host tests.
The YAML-plan path still does not record activity failures (the interpreter fails the workflow before a hook runs).
