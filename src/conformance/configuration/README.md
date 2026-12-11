# Shared YAML configuration conformance fixtures

This directory is the language-neutral contract test corpus for Foundgine YAML schema v1 (models are contracts, integrations bind them).

- `schema/foundgine.schema.json` — JSON Schema Draft 2020-12 structural contract.
- `valid/` — six valid examples covering API, DB, service, HTTP endpoint extensions and multiple entity versions.
- `invalid/` — fourteen invalid examples. Some are intentionally schema-valid and must fail semantic validation; the fixture manifest records the expected failure category.
- `fixture-manifest.json` — schema/semantic expectations and six canonical fingerprint golden values. The goldens were produced by `tools/yaml-pipeline/yaml_contract.py`; the C# and Java compilers must confirm them.

Both Runtime compiler implementations consume these exact fixtures. Do not maintain language-specific copies. The normative rules are in `docs/architecture/yaml-configuration-v1.md`; the current compiler stage is described in `docs/architecture/yaml-configuration-v1-implementation.md`.

The canonical fingerprint is SHA-256 over compact UTF-8 JSON after recursively sorting object keys, preserving array order, and applying the declared defaults (`nullable: false`, `contractVersion: version`). YAML comments, whitespace and mapping-key order do not affect it.

## Platform corpus (declarative model platform)

`platform/` holds fixtures for the platform extension of the same `schemaVersion: 1` contract, with its own `platform/fixture-manifest.json`. Unlike the base manifest, every invalid entry carries a `reason` that is a stable error code, and `tools/yaml-pipeline/validate_contract.py` checks that the reference reports exactly that code. Only the Python reference consumes it today; the C# and Java compilers adopt it when they implement the extension. Specification: `docs/architecture/yaml-configuration-platform.md`.

## DB/API integration compilation

`FoundgineYamlIntegrationCompiler` compiles the integrations bound to selected model versions into the same host-neutral DB/API integration plan in C# and Java. The plan carries source references, endpoint definitions, operation contracts, claims and execution policy metadata. It deliberately does not resolve secrets, open database connections or issue HTTP requests; those responsibilities remain with host-owned configuration and the existing authorized execution path.

The invalid fixture `invalid/missing-api-base-url-ref.yaml` verifies that an HTTP domain cannot be activated without a host-owned base URL reference.

## Stitching sample

`stitching/customer-orders.yaml` is a multi-source sample used by the stitching end-to-end tests in both languages (API-backed `Customer`, DB-backed `Order`, `Customer.Orders` relationship). It is intentionally **not** listed in `fixture-manifest.json`: its canonical fingerprint must be computed by the real compiler, not written by hand, and both language test suites read that manifest. Add it, with a golden fingerprint, once it has been compiled.


## Automated pipeline gate

Run the complete shared-contract + C# + Java YAML test pipeline from the repository root with `tools/yaml-pipeline/run.ps1` (Windows) or `tools/yaml-pipeline/run.sh` (Linux/WSL/macOS). The matching GitHub Actions workflow is `.github/workflows/yaml-configuration-pipeline.yml`; it runs on relevant changes and supports manual dispatch. See [`tools/yaml-pipeline/README.md`](../../../tools/yaml-pipeline/README.md) for prerequisites, stages, report locations and the explicit real-host integration boundary.
