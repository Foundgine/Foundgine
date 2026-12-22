# Samples

Every YAML-driven sample lives here, in the same shape (see [`../README.md`](../README.md)):
`<name>/{codegen.yaml, definitions/, reference/, README.md}`. Generated code is never here; it is in `codegen/output/<name>/`.
`python codegen/generate.py --list` prints every sample with its kind.

| Sample | Kind | What it is | Consumed by (`mirrors` in its `codegen.yaml`) |
| --- | --- | --- | --- |
| `Customer360` | federation | CRM, Finance and Support composed by two workflows: `customer-health` and `customer-collections` | `src/federation` |
| `supply-chain` | contracts | The Supply Chain roots (`advanced`, `yaml-only`) shared by the C# and Java samples | `src/csharp/samples`, `src/java/samples`, `tools/check-advanced-yaml-sample.py`, `tools/yaml-pipeline` |
| `product-catalog` | contracts | The platform compiler example (models, database/search/graph/vector integrations, grounding) | `src/platform` (`run.sh`, tests) |
| `shop-comparison`, `coffee-beanery`, `supply-chain-benchmark`, `high-assurance-banking`, `mapping-benchmark` | contracts | The domain shapes of the performance and end-to-end benchmarks | the benchmark projects they name |

Samples hold language-neutral contracts and fixtures consumed by multiple projects. They are not a source-code area: C# and Java hosts,
tests, build files and runtime configuration remain in their respective project trees.

## Supply Chain contracts

Both Supply Chain roots live in `supply-chain/definitions/`, allowing them to share provider assets without copying them:

- `advanced.yaml` plus `advanced/` is the shared Advanced semantic overlay and its model, integration and authorization declarations. C# and Java Advanced hosts consume this same tree. It is the one root named in `roots:` of `supply-chain/codegen.yaml`, so it is the one that is generated.
- `yaml-only.yaml` plus `yaml-only/` is the separate YAML-only contract. Its C# and Java hosts consume this same tree.
- `assets/supplychain-postgres.yaml` is the one canonical PostgreSQL asset referenced by both roots.
- `supply-chain/reference/schema.sql` is the reference PostgreSQL schema for the YAML-only contract (hand-kept, not generated).

Do not add language-specific source or duplicate contract files here. Update the canonical definition and its consuming project references instead.

Validate the YAML-only sample from the repository root:

```bash
python tools/check-advanced-yaml-sample.py
```

## Run generated tests

Each input sample has a `run-tests.ps1` and `run-tests.sh` launcher. From that sample's folder, run:

```powershell
./run-tests.ps1
```

```bash
./run-tests.sh
```

These call the shared `codegen/run-tests` runner for that sample. To run every sample from the repository root:

```powershell
./codegen/run-tests.ps1
```

```bash
./codegen/run-tests.sh
```

The runner executes the seven C# and Java contract-test projects and, for Customer360, the C# federation and scenario test projects. It reports a clear failure when a required toolchain or generated Java federation project is missing.
