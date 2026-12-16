# Sample reorganisation and duplicate audit

Date: 2026-12-11

## Ownership rules applied

- C# implementation, project files, tests and host configuration stay under `src/csharp/samples/`.
- Java implementation, Maven configuration, tests and host configuration stay under `src/java/samples/`.
- `codegen/input/` contains only shared, language-neutral definitions and fixtures; it is not a miscellaneous source-code location.
- `src/platform/` contains platform compiler code, platform tests, platform-specific declarations and generated platform artifacts. It does not contain C# or Java application implementations.
- `src/conformance/configuration/` remains the established shared compiler-fixture corpus.

## Final shared Supply Chain layout

```text
codegen/input/
├── README.md
└── supply-chain/
    ├── README.md
    ├── database/
    │   └── schema.sql
    └── definitions/
        └── supply-chain/
            ├── advanced.yaml
            ├── yaml-only.yaml
            ├── assets/
            │   └── supplychain-postgres.yaml
            ├── advanced/
            │   ├── authorization.yaml
            │   ├── models/
            │   └── integrations/
            └── yaml-only/
                ├── models/
                └── integrations/
```

The Advanced and YAML-only roots remain separate because they are different contracts with different responsibilities. Both roots resolve the same PostgreSQL asset from the shared `assets/` directory. Their model and integration fragments are not interchangeable and were not blindly merged.

## Reconciled duplicates and moves

- Moved the Advanced root YAML and its authorization, model and integration fragments out of `src/csharp/samples/Foundgine.SupplyChain.Advanced/` into the shared definitions tree.
- Moved the YAML-only root and its fragments from the previous top-level `codegen/input/supply-chain/definitions/` layout into the same shared definitions root.
- Removed the second byte-identical `supplychain-postgres.yaml`; both roots now include the one canonical asset.
- Moved the generated/reference `schema.sql` out of `definitions/` into `codegen/input/supply-chain/reference/`, keeping `definitions/` language-neutral YAML only.
- Removed project-local YAML ownership from the C# Advanced and YAML-only projects. Their project files embed the shared source; Java Maven resource mappings package the same shared files without local copies.
- Kept platform workflows, services, evidence, composition declarations and generated manifests under `codegen/input/product-catalog/` and `codegen/input/supply-chain/` (their platform JSON is generated into `codegen/output/<name>/platform/`); these are platform examples, not duplicate C# or Java implementations.

## References and generated files updated

- C# embedded-resource paths and logical resource names.
- Java Maven resource roots and classpath root names.
- C# and Java YAML host resource lookups and tests.
- Advanced authorization and semantic configuration generator inputs; generated C# and Java adapters were regenerated.
- YAML sample validation and pipeline preflight paths.
- Platform compile runner, platform test support and generated platform manifests.
- CI path filters, current architecture documentation, repository index and repomix snapshots.

## Verification

Passed:

- `python tools/check-advanced-yaml-sample.py` — 18 model documents, 17 logical models and 17 tables.
- `sh src/platform/run.sh --compile-only` — both platform examples compile and generated artifacts are current.
- Platform test modules: `test_cli_and_import`, `test_contracts`, `test_determinism`, `test_domain_metadata`, `test_enterprise_bridge`, `test_grounding`, `test_mapping`, `test_registry`, `test_resolution`, `test_services` and `test_stitching_runtime`.
- `test_semantics.Committed` and `test_semantics.V1Import` — 5 tests passed, including current generated artifacts and shared YAML imports.
- `python tools/generate-repo-index.py --check` and `python tools/pack-repomix.py --check`.
- Resource-path audit confirmed both C# and both Java hosts map their root documents and shared PostgreSQL asset from the shared definitions directory.
- Exact-content audit found no duplicate YAML files inside the shared Supply Chain definitions tree.

Not verified in this environment:

- .NET and Maven builds: neither `dotnet` nor `mvn` is installed in the execution environment.
- The full platform `test_semantics` module did not complete within the execution time limit; its focused import and committed-artifact tests passed.
- `tools/yaml-pipeline/validate_contract.py` reaches its enterprise sample checks but cannot finish because this uploaded repository has no `src/enterprise/crm/src/Crm.Api/Configuration/crm.yaml` or `src/enterprise/erp/src/main/resources/foundgine/erp.yaml`. Those missing files are outside this sample reorganisation and were not fabricated or silently skipped.
