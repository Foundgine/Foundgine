# codegen: one input folder, one command

Every generator of the repository starts here. **Everything is a sample**, and every sample has the same shape:

```
codegen/input/<name>/          shipped with the repository
codegen/input/<name>/      yours: drop one in with the same shape (a name in both resolves to definitions/)
    codegen.yaml                 manifest: description, mirrors (projects that consume it), roots / v1Models (contract samples)
    definitions/                 the input YAML and nothing else
    reference/                   optional: hand-kept reference files, e.g. a SQL schema (never generated)
    README.md                    optional

codegen/output/<name>/           everything generated from it (never edit by hand; ends with SHA256SUMS)
```

What a sample generates follows from its definitions, not from where it lives:

| Kind | Chosen when | `codegen/output/<name>/` holds |
|---|---|---|
| `federation` | `definitions/federation.yaml` exists (`domain.name` must equal `<name>`) | `sync/` (plan, migrations, Kafka topics, Debezium), `catalogs/`, `csharp/` and/or `java/` (one project per service), `run/`, `definitions/` |
| `contracts` | everything else | `csharp/`, `java/` (contract types, catalog, entities, evidence types), `platform/` (the platform compiler's manifests) |

```sh
pip install -r codegen/requirements.txt     # PyYAML only
python codegen/generate.py                  # validate and regenerate every sample into codegen/output/<name>/
python codegen/generate.py --list           # the samples found, their kind and where their output goes
python codegen/generate.py --only NAME      # one sample (repeatable)
python codegen/generate.py --check          # verify only (what CI runs)
python codegen/generate.py --clean          # delete all generated code, keep the YAML
```

Contract samples can also be generated on their own: `python codegen/generate_contracts.py [--only NAME] [--check]`, or from any
definitions folder: `python codegen/generate_contracts.py --definitions DIR --name Shop --out DIR`.

The `shop-comparison` sample also has a runtime-adapter generator, invoked automatically by the main entry point. It generates the C# and Java Foundgine model and authorization adapters, Java API records and JPA entity classes from the same Shop YAML. Its source generator is `codegen/input/shop-comparison/generator/generate_runtime.py`; `python codegen/generate.py --only shop-comparison --check` verifies both the contract output and these runtime sources.

The [app generator](https://foundgine.io/spec-form/) writes YAML in this shape: its **Zip for repo codegen** button
downloads `codegen/input/MyApp/`: unzip it at the repository root and run `python codegen/generate.py`. For the
**Just the YAML** download, unzip into `codegen/input/MyApp/` and run the same command.

### Targets: the classes an application uses

`Entities/` holds flat immutable records. A contract sample can also declare `targets:` in its `codegen.yaml` to get C#
classes shaped for one consumer (navigations, `Row` suffix, renames, owned value objects), written to
`codegen/output/<n>/targets/<id>/` and linked by that project's `.csproj`. Keys are documented in
[`foundgine_codegen/targets.py`](foundgine_codegen/targets.py). Used by `shop-comparison` and `mapping-benchmark`. C# only.

| In this folder | Purpose |
|---|---|
| [`GENERATOR-GUIDE.md`](GENERATOR-GUIDE.md) | Every command, flag, exit code and recipe |
| [`input/README.md`](input/README.md) | The shipped samples and what consumes them |
| `foundgine_codegen/` | `discovery.py` (finds and validates samples), `contracts_gen.py`, `contract_sample.py`, `sums.py` |
| `schemas/` | Copy of `src/platform/contracts/schemas` (edit the original; generation syncs the copy) |
| `generate.py`, `generate.sh`, `generate.ps1` | The entry point and its shell wrappers |
| `tests/` | Discovery rules, repository invariants (`test_samples.py`), generation |

Authored as YAML: IntegrationKind, Capability, Protocol, Provider, Extension, Adapter, Model, Integration, Grounding,
Workflow, Service, Evidence, Composition. IntentDomainMetadata is derived by the compiler, and ActivityMetadataEnvelope
is a runtime shape, so only its type is generated. Database bindings from YAML v1 are PostgreSQL only.

## Python package and whole solutions

The generator is also the `foundgine-codegen` package ([package/README.md](package/README.md)): `generate_solution` and
`foundgine-codegen solution` turn an app generator setup into a complete solution. The website runs the same wheel in the
browser. After changing the generator, `templates/`, the platform compiler, schemas or registries, rebuild it:

```sh
python tools/build-codegen-package.py          # website wheel and codegen/package/dist/
python tools/build-codegen-package.py --check  # what CI runs
```

## Run the generated tests

Every sample in `codegen/input/<name>/` has a `run-tests.ps1` and `run-tests.sh` launcher.
Run one sample from its input folder, or run all eight from the repository root:

```powershell
./codegen/run-tests.ps1
./codegen/input/coffee-beanery/run-tests.ps1
```

```sh
./codegen/run-tests.sh
./codegen/input/coffee-beanery/run-tests.sh
```

The seven contract samples run their C# executable test project and Java contract runner. Customer360 runs its C# federation test project and generated scenario test project. Java Customer360 scenario execution is reported separately as blocked until a Java test project wires `ScenarioTests.java` to `src/federation/java` and the generated catalog.
