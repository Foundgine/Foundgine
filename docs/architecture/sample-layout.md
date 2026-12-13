# Sample project and shared-contract layout

Sample ownership is language-first. C# implementation, project files, tests and host configuration belong under `src/csharp`; Java equivalents belong under `src/java`. Platform compiler source, tests and platform-specific examples belong under `src/platform`.

## Shared Supply Chain definitions

`codegen/samples` is not a miscellaneous implementation directory. It contains only language-neutral shared contracts and fixtures. The two Supply Chain contracts are intentionally distinct:

- `codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml` and `advanced/` contain the Advanced semantic overlay and its model, integration and authorization fragments. The C# Advanced and Java Advanced projects both consume this same tree.
- `codegen/samples/supply-chain/definitions/supply-chain/yaml-only.yaml` and `yaml-only/` contain the separate YAML-only contract. The C# and Java YAML-only hosts both consume this same tree.
- `codegen/samples/supply-chain/database/schema.sql` is the generated/reference SQL schema for the YAML-only contract.

The PostgreSQL asset used by the Advanced contract is referenced from the YAML-only contract's shared asset file; it is not copied into the Advanced tree.

## Platform examples

`codegen/samples/platform-examples` contains platform declarations and generated compiler artifacts. It consumes the canonical shared Advanced contract through `src/platform/run.sh` and the platform test support module. It does not own copies of C# or Java application implementations.

## Conformance

The existing `src/conformance/configuration` fixture corpus remains in its established location. It is shared compiler input, not a language-specific sample implementation.

## Validation

From the repository root:

```bash
python tools/check-advanced-yaml-sample.py
sh src/platform/run.sh --compile-only
python tools/generate-repo-index.py --check
python tools/pack-repomix.py --check
```

C# and Java builds should additionally be run in an environment with the .NET SDK and Maven installed.
