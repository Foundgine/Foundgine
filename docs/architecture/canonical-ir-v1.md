# Canonical model IR v1

The canonical IR is the language-neutral, resolved form of a validated `schemaVersion: 1` YAML document. Generators read it
instead of reading YAML.

| Implementation | Source |
|---|---|
| Python (reference) | `codegen/foundgine_aot/canonical_ir.py` |
| C# | `src/csharp/Foundgine.Runtime/Configuration/FoundgineCanonicalIr.cs` |
| Java | `src/java/foundgine-runtime/src/main/java/com/foundgine/runtime/configuration/FoundgineCanonicalIr.java` |

All three must produce the same bytes. Golden files are in `src/conformance/configuration/ir/`; `cases.json` lists the sources.

## Rules

- The input is the include-merged, validated and normalized document.
- Every resolved value is explicit and is `null` when absent.
- Collections keyed by identity are sorted ordinally. Properties and columns keep declaration order.
- JSON is compact UTF-8 with ordinally sorted object keys. A golden file ends with one newline.
- `sourceFingerprint` is the YAML contract fingerprint.
- `services` contains platform services only (services without `kind`).

Hook `serviceRef` and workflow `activityServiceRefs` may name any declared service.

## Updating goldens

Run `FOUNDGINE_UPDATE_GOLDEN=1 python -m unittest discover -s codegen/tests`, review the diff, then run the C# and Java tests.
