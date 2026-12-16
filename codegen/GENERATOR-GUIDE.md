# Generator guide

Every command for generating, verifying, copying and cleaning the generated code of every federation definition set (`Customer360` today) and, in the same way, every contract sample. All
commands run from the **repository root**. `python` below means Python 3.12+ (`python3` on Linux/macOS, `py` or
`python` on Windows).

Setup, once:

```sh
pip install -r codegen/requirements.txt     # PyYAML only
```

## Quick reference

| I want to... | Command |
|---|---|
| Generate everything | `python codegen/generate.py` |
| Check nothing is stale (writes nothing) | `python codegen/generate.py --check` |
| Preview what a clean would delete | `python codegen/generate.py --clean --dry-run` |
| Delete all generated code, keep the YAML | `python codegen/generate.py --clean` |
| Same, without the confirmation prompt | `python codegen/generate.py --clean --yes` |
| Generate without the rule checks | `python codegen/generate.py --skip-validate` |
| Write the output to another folder | `python codegen/generate.py --output-dir <dir>` |
| Show the built-in help | `python codegen/generate.py --help` |

Shell wrappers do the same thing and pass every flag through:

```sh
sh codegen/generate.sh [flags]              # Linux / macOS
./codegen/generate.ps1 [flags]              # PowerShell
```

## What `generate.py` does

Without flags it runs, in order, and stops at the first failure:

1. `src/federation/tools/platform_check.py`: validates the YAML (ownership, events, subscriptions, composition,
   capture and sync rules, negative cases).
2. `src/federation/tools/generate_catalog.py`: writes the C# and Java application catalogs.
3. `src/federation/tools/sync_codegen.py`: writes the sync plan, PostgreSQL migrations, Kafka topics, Debezium
   connectors and platform artifacts to `codegen/output/<set>/sync/`.
4. `src/federation/tools/generate_project.py`: writes the C# and/or Java solution to `codegen/output/<set>/` (see below).
5. Writes `codegen/output/<set>/SHA256SUMS`.

Everything is written next to the generator, in `codegen/output/`, never inside `src/`.

The only input is the sample: `codegen/input/<name>/definitions/` (or `codegen/input/<name>/definitions/`). Edit the YAML, never the generated output.

## Definition sets

Every sample whose `definitions/` holds a `federation.yaml` is a **definition set** (the other samples are contract samples; see [README.md](README.md)), generated on its own into
`codegen/output/<Name>/`. `generate.py` runs every set in turn; `--only Name` (repeatable) limits it to some.

| Set | Domains | Composite (stitching worker) | Ports |
|---|---|---|---|
| `Customer360` | crm, finance, support | `customer-health-api` | 4801-4803 (owner APIs 4811-4813) |
| `SupplyChain` | procurement, logistics, compliance | `supplier-health-api` | 4851-4853 (owner APIs 4861-4863) |

Rules, enforced before anything is generated (`src/federation/tools/definition_sets.py`):

- The folder name must equal `domain.name` in `federation.yaml`, so the input and output trees line up.
- Sets run side by side, so two sets may not use the same owner port, event topic or connection-string secret.
- An output folder without a definition set is reported (and fails `--check`); delete it or restore the set.
- Nothing generic may name a set: the generated code of one set must not mention another's names (tested in
  `src/federation/tools/tests/test_definition_sets.py`).

To add a set, copy a sample folder under `codegen/input/`, rename it and `domain.name`, choose unused ports, secrets and topics,
give `scenarios.yaml` an `identityField` and a `boundary`, and run `python codegen/generate.py`. The tools that read a single set
(`platform_check.py`, `sync_codegen.py`, the Python sync runtime) take `--definitions DIR` or `FOUNDGINE_DEFINITION_SET=<Name>`;
without either they work on `Customer360`.

Conformance scenarios list `domains` and `options` in any order (both are compared sorted). Run a set's scenarios with
`java ... com.foundgine.federation.FederationCli conformance codegen/input/<Name>`.

## Flags

| Flag | Applies to | Meaning |
|---|---|---|
| `--check` | generate | Verify only. Runs each tool's own `--check` and verifies `codegen/output/SHA256SUMS`. Writes nothing. Exit 1 if anything is stale. This is what CI runs. |
| `--language csharp\|java\|both\|ask` | generate, check | Language of the generated project for this run. Overrides the `language` property of `codegen/generator.yaml` (shipped as `auto`: use the `host:` of each domain in enterprise.yaml). `ask` prompts and needs a terminal; without one the run stops and tells you to pass a value. |
| `--skip-validate` | generate, check | Skip step 1 (`platform_check.py`). CI runs that check as its own step, so its codegen step uses this. |
| `--output-dir DIR` | generate, check, clean | Use `DIR` instead of `codegen/output`. The repository's builds only read `codegen/output`. |
| `--clean` | | Delete all generated code and keep the YAML. Cannot be combined with `--check`. |
| `--dry-run` | `--clean` only | List what would be deleted; delete nothing. |
| `--yes`, `-y` | `--clean` only | Do not ask for confirmation. Required when there is no terminal (scripts, CI). |
| `-h`, `--help` | | Show usage. |

`--dry-run` and `--yes` without `--clean` are rejected.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Success. With `--check`, everything is current. |
| 1 | A step failed, something is stale (`--check`), or `--clean` was refused or aborted. The message says which. |
| 2 | Invalid command-line flags. |

## Copy and paste

`codegen/output/` is a ready-to-copy tree. `SHA256SUMS` lets you verify a copy.

| Path | Contents |
|---|---|
| `output/sync/sync-plan.v1.json` | Language-neutral sync plan the runtimes consume |
| `output/<set>/sync/db/<service>/` | Per-service PostgreSQL migrations |
| `output/sync/kafka/topics.v1.json` | Kafka topic plan |
| `output/sync/debezium/` | Debezium outbox connector configs |
| `output/sync/platform/` | Platform compiler artifacts and manifest |
| `output/Customer360/csharp/` | Complete C# solution: `Customer360.slnx`, `shared/` (generic code chosen by the YAML), `services/<service-id>/` (one folder and project per service/asset) |
| `output/catalogs/csharp/`, `output/catalogs/java/` | `GeneratedFederationCatalog.g.cs` (C#) and `GeneratedFederationCatalog.java` (Java) |

Verify a copy on Linux/macOS: `cd codegen/output && sha256sum -c SHA256SUMS`.

## Choosing the language: C# or Java

The language is chosen **per service** from `codegen/input/Customer360/definitions/integration/enterprise.yaml`: each service is generated only in the language of its domain's `host:`. A service of a `java` domain exists only under `output/Customer360/java/`, a service of a `csharp` domain only under `output/Customer360/csharp/`; nothing is emitted twice and a language with no services is not generated at all (its folder is removed).

```yaml
domains:
- { name: crm,     host: csharp, ... }   # crm-api            -> csharp/services/crm-api
- { name: finance, host: java,   ... }   # finance-api        -> java/services/finance-api
- { name: support, host: java,   ... }   # support-api        -> java/services/support-api
serviceHosts:                            # optional; only for services that belong to no query domain
  customer-health-api: java              # the stitching worker
```

The stitching worker (`customer-health-api`, a composite service) belongs to no query domain, so it takes the language shared by the owner services it subscribes to. When those owners are hosted in different languages, generation stops and asks you to declare it with `serviceHosts` as above. `serviceHosts` may also override the host of any other service.

`codegen/generator.yaml` may hold an explicit override `language: csharp | java | both | ask` (shipped as `auto`, meaning use enterprise.yaml). `csharp` or `java` generates every service in that language, ignoring the hosts; `both` is the only setting that emits a service in both languages. `ask` prompts "Is the project Java, C# or both?" and offers to save the answer. `--language` overrides everything for one run.

Build it with `cd codegen/output/Customer360/java && mvn package -DskipTests`. Inside the repository a profile (`foundgine-repository`) adds `foundgine-core`, `foundgine-core` and `foundgine-runtime` from `src/java` to the same build, so nothing has to be installed first; a copy outside the repository resolves them from your Maven repository instead.

The Java solution has one Maven module per Java service: owner write APIs and, when it is hosted in Java, the `customer-health-api` stitching worker (Temporal + Kafka, generic code in `src/federation/java-stitching`). Workers reach owners of the other language over their HTTP endpoints. The Java Temporal federation host (`Foundgine.Federation.Host` / `.Temporal`) is not generated; use the C# host for that.
Output goes to `codegen/output/Customer360/csharp/` and/or `.../java/`, and `definitions/` sits beside them; the generated `README.md` lists the language of each service.

Each generated solution also carries **contract tests**, generated from the same metadata as the services: for every service of that language they assert the declared domain host, the endpoint port, the sync plan's database asset, event topic and subscriptions, and that the generated catalog still matches the YAML (domains, models, properties). When the definitions change without regenerating, they fail. Java: `shared/<domain>-federation/src/test/.../ServiceContractTest.java` (JUnit 5, run by `mvn test`). C#: the `shared/Foundgine.Federation.Tests` xUnit project (run by `dotnet test`). A language with no services has no tests.

Every generated entry point (`Program.cs` of each C# service, `Main.java` of each Java module) is completed with the `using` / `import` lines for the generic Foundgine types, the JDK types and the well-known external types (Npgsql, Temporal, `System.Text.Json`) it references, so the projects compile without relying on implicit usings. The Maven and csproj dependencies already follow what the generic code imports (Temporal and Kafka for the stitching worker, Npgsql and Confluent.Kafka for C#).

## The generated C# solution

`output/Customer360/csharp/` is built from the YAML and nothing is written to `src/`. The generic code is copied from the read-only
`src/federation/csharp` projects and selected by what the YAML declares: the engine, catalog and CLI always; `Foundgine.Federation.Sync`
when `enterprise.yaml` declares `sync`; `Foundgine.Federation.Temporal` and `Host` when a workflow uses `engine: temporal`.
Every service in `services.yaml` gets `services/<id>/<id>.csproj`: an owner write API, or the stitching worker for a service with `composition`.
Each service owns one asset (database); its migrations are linked from `output/<set>/sync/db/<id>/`. Build it with `dotnet build codegen/output/Customer360/Customer360.slnx`.

## Start clean (keep only the YAML)

To begin your own project without the generated code:

```sh
python codegen/generate.py --clean --dry-run   # 1. preview exactly what would be deleted
python codegen/generate.py --clean             # 2. delete (asks: Delete these files? [y/N])
python codegen/generate.py                     # 3. later: generate fresh code from your YAML
```

`--clean` deletes only the generators' own outputs: `codegen/output/` and Python bytecode caches of the generator tools. `codegen/input/` and every
other YAML file are never touched, and a YAML file found inside a deleted folder is kept. Without a terminal and
without `--yes` it refuses to delete anything.

While the workspace is clean, the federation C#/Java builds and every `--check` command fail until you regenerate.
That is expected. Running `python codegen/generate.py` restores the sample's output exactly.

## Running one generator on its own

These are what `generate.py` calls. Use them to work on a single step.

```sh
python src/federation/tools/platform_check.py --definitions codegen/input/Customer360/definitions   # validate one set's YAML only (default: Customer360)
python src/federation/tools/generate_catalog.py                # write the C# and Java catalogs to codegen/output/<set>/catalogs
python src/federation/tools/generate_catalog.py --check        # fail if the catalogs are stale
python src/federation/tools/generate_catalog.py --out DIR      # write somewhere else (default: codegen/output/<set>/catalogs)
python src/federation/tools/sync_codegen.py                    # write codegen/output/<set>/sync/
python src/federation/tools/sync_codegen.py --check            # fail if the generated tree is stale
python src/federation/tools/sync_codegen.py --definitions DIR  # use another definitions folder
python src/federation/tools/sync_codegen.py --out DIR          # write somewhere else (default: codegen/output/<set>/sync)
```

Their tests, as CI runs them:

```sh
python -m unittest discover -s codegen/tests -v   # shared generation engine
python -m unittest discover -s src/federation/tools/tests -v              # catalog generator contract
```

## Recipes

- **I changed a YAML file:** `python codegen/generate.py`, then commit the YAML and everything it regenerated.
- **CI says "stale generated files":** someone changed the YAML or a generator without regenerating. Run
  `python codegen/generate.py` and commit the result.
- **CI says "codegen/output checksums are stale":** the same fix; `python codegen/generate.py` rewrites everything.
- **Generate into a scratch folder:** `python codegen/generate.py --output-dir /tmp/out`. The repository builds do not
  read that folder; copy its files where you need them.
- **Use it in a script:** `python codegen/generate.py --clean --yes && python codegen/generate.py`.

## Where things live

| What | Where |
|---|---|
| Input (the only thing you edit) | `codegen/input/<name>/definitions/` or `codegen/input/<name>/definitions/` |
| Generators | `src/federation/tools/`, driven by `codegen/generate.py` |
| Generated output (the builds consume it, verified in CI, never edit by hand) | `codegen/output/` (`sync/` and `catalogs/`), next to the generator, not inside `src/` |

## Using the generated code in your own project: point it at the real packages

The generated code in `codegen/output/` is compiled inside this repository, against the sibling source projects:

- the C# catalog is compiled by `src/federation/csharp/Foundgine.Federation` (it references `Foundgine.Workflow` and `Foundgine.Runtime` as projects);
- the Java catalog is added as a source root of `src/federation/java` (`foundgine-core` and `foundgine-runtime` come from this repository's `src/java`).

The generators do not pin a Foundgine version. When you copy the generated code into your own solution you must point
it at the real Foundgine packages yourself:

1. Replace the project references with the published packages at the version you use: NuGet `Foundgine.Workflow` and `Foundgine.Runtime`, Maven `io.foundgine:foundgine-core` (workflow contracts are included) and `io.foundgine:foundgine-runtime`.
2. The catalogs also use the federation engine (`Orchestrator`, `Definitions`, `DomainEndpoint` and related types) from `src/federation`. It is not published as a package, so copy or reference that source as well.
3. Regenerate with `python codegen/generate.py --output-dir <dir>` whenever the YAML changes and copy the files over.

## Running the generated project locally (`codegen/output/<Set>/run/`)

`generate_run.py` (called by `generate.py`) writes, per set, a `run/` folder: `docker-compose.yml` (PostgreSQL with one database per service, Kafka, a Temporal dev server), `env.sh`/`env.ps1` (JDBC URLs, Kafka bootstrap, dev operator token, owner URLs), `build.sh`/`build.ps1` (restore packages and build: `mvn install` / `dotnet build`) and `up`/`down` scripts that also create the Kafka topics of `sync/kafka/topics.v1.json` and start the owner APIs before the stitching worker. Host ports derive from the set's lowest domain port, so two sets run side by side. Project metadata (license, URL, SCM, description) is written into the generated `pom.xml` and `Directory.Build.props`.
