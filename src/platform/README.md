# Foundgine platform compiler

`src/platform` contains the provider-neutral declarative platform compiler and its canonical contract/registry inputs. It compiles model, integration, retrieval/grounding, relationship, vocabulary, workflow, Service, Evidence, composition and stitching declarations into deterministic JSON artifacts.

The compiler is a build-time component, not a second runtime or workflow engine. Its generated workflow mappings and per-domain metadata are consumed by the existing C# and Java workflow libraries and host/Temporal adapters. Execution continues through the existing Foundgine semantic operation, authorization and provider boundaries.

## Run

Requires Python 3.12+ and PyYAML. From the repository root:

```sh
python3 -m pip install -r src/platform/requirements.txt
sh src/platform/run.sh
```

To regenerate committed compiler outputs after changing contracts, registries, examples or the YAML v1 importer:

```
# Validate federation definitions
py .\src\federation\tools\platform_check.py

# Generate C# and Java federation catalogs
py .\src\federation\tools\generate_catalog.py

# Synchronize generated artifacts
py .\src\federation\tools\sync_codegen.py
```

To run all of the federation generators with one command, or to clear generated code, see [codegen/GENERATOR-GUIDE.md](../../codegen/GENERATOR-GUIDE.md).

Or run all three with one command, and see every option (`--check`, `--clean`, `--dry-run`, `--yes`), in the [generator guide](../../codegen/README.md): `python codegen/generate.py`.

The command compiles both the Product Catalog and Supply Chain examples, checks generated-artifact drift, and runs the compiler tests. `--regenerate` intentionally rewrites generated artifacts; normal CI only checks them.

## Layout

- `contracts/schemas/`: versioned JSON Schemas for platform contracts.
- `registries/`: capability, protocol, adapter, extension and provider catalogues.
- `compiler/foundgine_platform/`: deterministic compiler, YAML v1 bridge and reference executors.
- `examples/`: provider-neutral sample contracts and checked-in generated output.
- `tests/`: compiler, validation, determinism, grounding, workflow, Service and stitching tests.
- `tools/`: schema and registry generation.

The Python stitching executor is a reference implementation. Production execution uses the C# / Java workflow runtimes and the configured Foundgine providers; no raw SQL, authorization bypass or independent workflow engine is introduced here.
