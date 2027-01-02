# Samples

Every YAML-driven sample lives here, in the same shape (see [`../README.md`](../README.md)):
`<name>/{codegen.yaml, definitions/, reference/, README.md}`. Generated code is never here; it is in `codegen/output/<name>/`.
`python codegen/generate.py --list` prints every sample with its kind.

| Sample | Kind | What it is | Consumed by (`mirrors` in its `codegen.yaml`) |
| --- | --- | --- | --- |
| `Customer360` | federation | CRM, Finance and Support composed by two workflows: `customer-health` and `customer-collections` | `src/federation` |
| `supply-chain` | contracts | The single Advanced Supply Chain YAML contract shared by C# and Java | `src/csharp/samples`, `src/java/samples`, `tools/check-advanced-yaml-sample.py`, `tools/yaml-pipeline` |
| `product-catalog` | contracts | The platform compiler example (models, database/search/graph/vector integrations, grounding) | `src/platform` (`run.sh`, tests) |
| `shop-comparison`, `coffee-beanery`, `supply-chain-benchmark`, `high-assurance-banking`, `mapping-benchmark` | contracts | The domain shapes of the performance and end-to-end benchmarks | the benchmark projects they name |

Samples hold language-neutral contracts and fixtures consumed by multiple projects. They are not a source-code area: C# and Java hosts,
tests, build files and runtime configuration remain in their respective project trees.

## Supply Chain contract

`codegen/input/supply-chain/definitions/advanced.yaml` is the single authoritative root for both Advanced Supply Chain samples. Its included model files declare the complete domain properties and semantic metadata; integration files declare persistence bindings and operation policies; authorization is declared alongside them. Both C# and Java load this same contract, and the code generator emits language-specific model contracts from it.

Application-specific workflows, provider implementations, API adapters and business behaviour remain in the language projects. They must not redefine model shape, aliases, relationships, persistence mappings or authorization policy already represented in YAML.

`assets/supplychain-postgres.yaml` is the shared PostgreSQL asset. `supply-chain/reference/schema.sql` is a reference schema and must be kept consistent with the integration declarations.

Validate the Advanced YAML sample from the repository root:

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
