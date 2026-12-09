# Foundgine YAML v1 pipeline test

This is the repeatable release/CI gate for the shared YAML configuration contract in Foundgine 3.4.7.

## Run locally

**Windows PowerShell** (from the repository root):

```powershell
.\tools\yaml-pipeline\run.ps1
```

**Linux / WSL / macOS**:

```bash
./tools/yaml-pipeline/run.sh
```

Prerequisites:

- Python 3.10+
- .NET SDK 10.x
- JDK 27
- Maven (the repository's Maven wrapper/toolchain policy still applies)
- Network access on first run to restore NuGet/Maven dependencies and install the two Python validator packages into an isolated virtual environment under the results directory

The default report directory is `artifacts/yaml-pipeline/`. Set `YAML_PIPELINE_RESULTS_DIR` to change it.

## Pipeline stages and coverage

| Stage | What it checks | Executable evidence |
|---|---|---|
| Contract preflight | Every shared fixture is listed; YAML parses without duplicate keys; Draft 2020-12 schema expectations match; stitching fixture exists | `validate_contract.py` |
| C# runtime + sample | YAML parser/compiler, valid and invalid fixtures, canonical fingerprints, semantic overlays and integration metadata registration, host bindings, authorization-before-dispatch, HTTP GET source, conversion and stitching; also compiles the Advanced Supply Chain YAML model with explicit Product versions and runs the enterprise workflow sample's YAML-backed metadata projection checks | `Foundgine.Configuration.Tests`, `Foundgine.SupplyChain.Advanced.Tests`, and `Foundgine.Workflow.CompilerChecks` |
| Java runtime + sample | Same shared fixture corpus and corresponding runtime capabilities; also compiles the Advanced Supply Chain YAML model and Product v1/v2 variants | `foundgine-runtime` YAML test classes and `foundgine-supply-chain-advanced` YAML test |
| Evidence verification | Ensures each expected test class emitted a report and executed tests; zero-test/fully-skipped results fail | `verify_reports.py` |

The CI workflow `.github/workflows/yaml-configuration-pipeline.yml` runs the contract preflight and then C# and Java runtime jobs independently on relevant changes. It is also manually runnable with `workflow_dispatch`.

## Important scope boundary

A passing pipeline proves the listed compiler, metadata, adapter-seam and stitching tests. It does **not** by itself prove a real production host's DI registrations, live credentials, real database provider execution, non-GET HTTP writes, or a full `FoundgineEngine` multi-source execution. The current stitching E2E tests deliberately use fake per-segment executors around the loopback HTTP source. Those remaining host/engine integration gates must be exercised by the consuming application's integration pipeline.

The shared fixtures and their contract are maintained under `src/conformance/configuration/`; do not create separate C# and Java fixture copies. The Advanced Supply Chain contract has one source file at `src/csharp/samples/Foundgine.SupplyChain.Advanced/supply-chain.yaml`; Maven maps that file into the Java classpath at `/foundgine/supply-chain.yaml`. The preflight fails if the Java resource mapping drifts or a duplicate Java YAML copy is added. It also compares all 17 table mappings and verifies Java covers every C# Advanced index declaration; the InventoryLot table alignment is delivered as Flyway V2 so V1 remains immutable. Enterprise Temporal workflow metadata references the Advanced C# project directly; it must not keep a third copy of the Supply Chain model or YAML. The preflight also validates the shared Advanced Supply Chain YAML contract and the separate enterprise CRM and ERP YAML documents. Enterprise host tests are part of their consuming application build, since those projects use the enterprise package/artifact assembly path rather than the source-only sample modules in this pipeline.
