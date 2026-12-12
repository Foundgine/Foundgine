# Generator guide

Every command for generating, verifying, copying and cleaning the Customer360 federation's generated code. All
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
| Write the snapshot to another folder | `python codegen/generate.py --snapshot-dir <dir>` |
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
   connectors and platform artifacts to `src/federation/generated/`.
4. Copies the result into `codegen/snapshot/`.

The only input is `src/federation/definitions/*.yaml`. Edit the YAML, never the generated output.

## Flags

| Flag | Applies to | Meaning |
|---|---|---|
| `--check` | generate | Verify only. Runs each tool's own `--check` and compares `codegen/snapshot/` with the canonical output. Writes nothing. Exit 1 if anything is stale. This is what CI runs. |
| `--skip-validate` | generate, check | Skip step 1 (`platform_check.py`). CI runs that check as its own step, so its codegen step uses this. |
| `--snapshot-dir DIR` | generate, check, clean | Use `DIR` instead of `codegen/snapshot`. |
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

`codegen/snapshot/` is a ready-to-copy tree. `SHA256SUMS` lets you verify a copy.

| Path | Contents |
|---|---|
| `snapshot/sync/sync-plan.v1.json` | Language-neutral sync plan the runtimes consume |
| `snapshot/sync/db/<service>/` | Per-service PostgreSQL migrations |
| `snapshot/sync/kafka/topics.v1.json` | Kafka topic plan |
| `snapshot/sync/debezium/` | Debezium outbox connector configs |
| `snapshot/sync/platform/` | Platform compiler artifacts and manifest |
| `snapshot/catalogs/` | `GeneratedFederationCatalog.g.cs` (C#) and `GeneratedFederationCatalog.java` (Java) |

Verify a copy on Linux/macOS: `cd codegen/snapshot && sha256sum -c SHA256SUMS`.

## Start clean (keep only the YAML)

To begin your own project without the generated code:

```sh
python codegen/generate.py --clean --dry-run   # 1. preview exactly what would be deleted
python codegen/generate.py --clean             # 2. delete (asks: Delete these files? [y/N])
python codegen/generate.py                     # 3. later: generate fresh code from your YAML
```

`--clean` deletes only the generators' own outputs: `src/federation/generated/`, the two `GeneratedFederationCatalog`
files, `codegen/snapshot/` and Python bytecode caches of the generator tools. `src/federation/definitions/` and every
other YAML file are never touched, and a YAML file found inside a deleted folder is kept. Without a terminal and
without `--yes` it refuses to delete anything.

While the workspace is clean, the federation C#/Java builds and every `--check` command fail until you regenerate.
That is expected. Running `python codegen/generate.py` restores the sample's output exactly.

## Running one generator on its own

These are what `generate.py` calls. Use them to work on a single step.

```sh
python src/federation/tools/platform_check.py                  # validate the YAML only
python src/federation/tools/generate_catalog.py                # write the C# and Java catalogs
python src/federation/tools/generate_catalog.py --check        # fail if the catalogs are stale
python src/federation/tools/sync_codegen.py                    # write src/federation/generated/
python src/federation/tools/sync_codegen.py --check            # fail if the generated tree is stale
python src/federation/tools/sync_codegen.py --definitions DIR  # use another definitions folder
python src/federation/tools/sync_codegen.py --out DIR          # write somewhere else (default: <definitions>/../generated)
```

Their tests, as CI runs them:

```sh
python -m unittest discover -s src/csharp/Foundgine.Aot/python/tests -v   # shared generation engine
python -m unittest discover -s src/federation/tools/tests -v              # catalog generator contract
```

## Recipes

- **I changed a YAML file:** `python codegen/generate.py`, then commit the YAML and everything it regenerated.
- **CI says "stale generated files":** someone changed the YAML or a generator without regenerating. Run
  `python codegen/generate.py` and commit the result.
- **CI says "codegen snapshot is stale":** the same fix; the snapshot is refreshed by the same command.
- **Generate into a scratch folder:** `python codegen/generate.py --snapshot-dir /tmp/snap`. The canonical output
  is still rewritten; only the snapshot copy goes elsewhere.
- **Use it in a script:** `python codegen/generate.py --clean --yes && python codegen/generate.py`.

## Where things live

| What | Where |
|---|---|
| Input (the only thing you edit) | `src/federation/definitions/` |
| Generators | `src/federation/tools/`, driven by `codegen/generate.py` |
| Canonical outputs the builds consume (do not move) | `src/federation/generated/` and the two `GeneratedFederationCatalog` files under `src/federation/csharp` and `src/federation/java` |
| Snapshot (copy of the above, verified in CI, never edit by hand) | `codegen/snapshot/` |
