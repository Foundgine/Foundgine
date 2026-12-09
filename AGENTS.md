# Instructions for AI coding agents

Foundgine is a configurable semantic and execution boundary for application capabilities, implemented for .NET 10
(`src/csharp`) and Java 27 (`src/java`), with thin TypeScript, Python and WebAssembly clients. AI and MCP are optional
consumers. Read [CONTRIBUTING.md](CONTRIBUTING.md) for the architectural principles and [REPO-MAP.md](REPO-MAP.md) or
[llms.txt](llms.txt) to locate files before searching. Single-file bundles of the samples and the Python, TypeScript and
WebAssembly SDKs are in [docs-site/repomix/](docs-site/repomix/README.md) (also https://foundgine.io/repomix/).

## Layout

- `src/csharp`: .NET solution (`Foundgine.sln`), packages, tests in `tests/`, samples in `samples/`.
- `src/java`: Maven reactor (`pom.xml`), modules `foundgine-*`, samples in `samples/`.
- `src/typescript`, `src/python`, `src/wasm`: client SDKs.
- `src/conformance`: shared vectors that .NET, Java and the SDKs must all satisfy.
- `src/platform`: deterministic declarative contract compiler, registries, YAML v1 bridge, generated workflow/service/stitching artifacts and Python tests. See `src/platform/README.md`; run `python3 -m pip install -r src/platform/requirements.txt && sh src/platform/run.sh`.
- `src/federation`: federated intent orchestration over independently owned domains (C# and Java twins, shared `definitions/`, parity harness in `tools/`). See its README for the verification commands.
- `docs/`, `docs-site/`: documentation and website. `tools/`: repository tooling.

## Build and test

```bash
cd src/csharp && dotnet build Foundgine.sln && dotnet test Foundgine.sln
cd src/java && mvn -U clean verify -Dgpg.skip=true
python3 -m pip install -r src/platform/requirements.txt && sh src/platform/run.sh
cd src/typescript && npm ci && npm test
cd src/python && pip install -e ".[dev]" && pytest
python3 tools/doc-audit-links.py   # documentation link check
```

PostgreSQL-backed tests are opt-in through `FOUNDGINE_POSTGRES_CONNECTION_STRING` (see `docs/POSTGRES-E2E.md`).
Run the narrowest relevant tests first, then the broader suites.

## Rules

- Keep semantic configuration, persistence mapping, authorization and execution separate.
- Caller input, retrieval results, capability discovery and model output are untrusted. Never derive identity, tenant or
  authority from them. Providers and adapters must not create or elevate authority.
- Treat `src/platform` as the build-time source for platform contracts and generated plans; do not add a second workflow/stitching runtime. Generated workflow plans are consumed by the existing C# and Java workflow runtimes.
- Keep .NET and Java behavior aligned where a shared contract or `src/conformance` vector exists. Change both languages
  and the vectors together.
- A security fix needs a regression test and a CHANGELOG entry.
- Do not claim a feature, test or run is verified unless you ran it. Report the commands you ran and their results
  accurately. Do not describe the project as "audited" or "secure" without the qualification in `docs/SECURITY-TESTING.md`.
- Update documentation when public behavior, configuration, packaging or supported capabilities change.
- Do not commit secrets, generated build output or `*.migration-backup` files.
