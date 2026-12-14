# codegen: generate or copy the federation artifacts

## Applications: YAML to typed C# and Java

The [app generator](https://foundgine.io/spec-form/) writes YAML; this folder turns it into code.

```sh
# 1. unzip the app generator download into codegen/apps/MyApp/
python codegen/generate_contracts.py           # 2. generate codegen/apps-output/MyApp/
python codegen/generate_contracts.py --check   # fail if output or schemas are stale
python tools/foundgine_init.py --path ../myapp --from MyApp-foundgine-yaml.zip   # optional: a workspace from the same YAML
```

| Folder | Purpose |
|---|---|
| `schemas/` | Copy of `src/platform/contracts/schemas` (edit the original; generation syncs the copy) |
| `apps/<name>/definitions/` | Input YAML: v1 configuration (`foundgine.root.yaml`) and platform contracts (`apiVersion: foundgine.io/v1`) |
| `apps-output/<name>/` | Contract types and catalog, model entities, evidence input/output types, platform JSON |

Authored as YAML: IntegrationKind, Capability, Protocol, Provider, Extension, Adapter, Model, Integration, Grounding,
Workflow, Service, Evidence, Composition. IntentDomainMetadata is derived by the compiler, and ActivityMetadataEnvelope
is a runtime shape, so only its type is generated. Database bindings from YAML v1 are PostgreSQL only.

Any definitions folder works: `python codegen/generate_contracts.py --definitions DIR --name Shop --out DIR`.


Everything the federation generators produce is reachable from this folder, so you can either **copy it** or
**regenerate it** without knowing where the individual tools live.

```sh
pip install -r codegen/requirements.txt     # PyYAML only
python codegen/generate.py                  # validate and regenerate everything into codegen/output/
python codegen/generate.py --check          # verify only (what CI runs)
python codegen/generate.py --clean          # delete all generated code, keep the YAML, for a clean start
```

| In this folder | Purpose |
|---|---|
| [`GENERATOR-GUIDE.md`](GENERATOR-GUIDE.md) | **The generator guide: every command, flag, exit code and recipe** |
| `generate.py`, `generate.sh`, `generate.ps1` | The entry point and its shell wrappers |
| `requirements.txt` | Python dependency (PyYAML) |
| `definitions/<set>/` | The inputs: one folder per federation (`Customer360`, `SupplyChain`) |
| `output/<set>/` | The generated code of each set (`sync/`, `catalogs/`, `java/` and/or `csharp/`) with `SHA256SUMS`; the builds consume it; never edit by hand |

The only input is `codegen/definitions/<set>/`; each set is generated on its own. See the definition-sets section of the guide.
