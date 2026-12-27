# Contributing to Foundgine

## Project identity

Foundgine is a configurable semantic and execution boundary for application capabilities. It separates application meaning, persistence mapping, authorization and execution from the interfaces and consumers that use them. Fluent configuration is the primary developer experience in C# and Java. AI, MCP and agent integrations are optional consumers; the project is conventional application infrastructure first.

## Architectural principles

- Keep semantic configuration, persistence mapping, authorization and execution separate.
- The application/host owns trusted identity, tenant context, secrets, domain invariants and policy.
- Treat caller input, retrieval, capability discovery and model output as untrusted; discovery is not authorization.
- Providers and interface adapters must not create or elevate authority.
- Prefer language-idiomatic fluent configuration; do not introduce annotations as the primary configuration mechanism unless the module explicitly requires them.
- Preserve existing ORM, database and domain infrastructure when designing integrations. Foundgine is not a universal replacement for them.
- Support incremental adoption and conventional use without AI or MCP.

## Working in this repository

The declarative platform compiler is in [`src/platform`](src/platform/README.md). Install its single Python dependency with `python3 -m pip install -r src/platform/requirements.txt`, then run `sh src/platform/run.sh` to check generated artifacts and run its tests. Use `sh src/platform/run.sh --regenerate` only when intentionally updating committed generated outputs.

- Read the nearest module README and the relevant architecture/wiki document before changing APIs.
- Verify exact API and feature maturity in the implementation, tests and CI. Do not infer parity between languages or providers.
- Keep .NET and Java behavior aligned where shared contracts require it, while respecting idiomatic implementation differences.
- Treat `src/platform` as the build-time compiler and contract source for generated semantic workflow plans. Reuse `Foundgine.Workflow` / `foundgine-core` and their runtime bindings; do not add a competing workflow or stitching engine.
- Update documentation when public behavior, configuration, package layout, integration status or supported capabilities change.
- Avoid unsupported claims of universal performance, security superiority or replacement of existing technologies.
- Run the narrowest relevant tests first, then broader build/test commands. Report the commands you ran and their results accurately.
- Do not mark a feature verified merely because it compiles in a different module or language.

## Documentation hierarchy

1. Implementation, tests and release/CI evidence for current behavior.
2. Module-specific README and API docs.
3. `docs/ARCHITECTURE.md`, `docs/wiki/` and language implementation maps.
4. Root README, `llms.txt` and `llms-full.md` for product framing and discovery.

If sources conflict, verify the implementation and update the affected docs. Keep the product message consistent across the README, website, wiki and `llms*` files.

## Security expectations

- Add a regression test for every security-relevant change.
- Report vulnerabilities privately as described in [SECURITY.md](SECURITY.md).
- See the [security knowledge base](docs/security/README.md).

## Submitting a contribution

Contributions are accepted as pull requests against `main` from a fork or a branch. Open an issue first for a large change or a new public API. Use the [pull request template](.github/PULL_REQUEST_TEMPLATE.md): say what changed and why, and list the commands you ran with their results. A maintainer reviews every pull request; changes under `.github/` and security-sensitive paths need review from the owners in [`.github/CODEOWNERS`](.github/CODEOWNERS).

Foundgine is licensed under the [Apache License 2.0](LICENSE). Contributions are submitted under the same license (section 5 of the license). Questions and bug reports go through [GitHub issues](https://github.com/Foundgine/Foundgine/issues); use the bug and feature templates.

## Requirements for acceptable contributions

- **Coding standards are enforced by the build.** C# builds with warnings as errors (`Directory.Build.props`). The Python SDK passes `ruff` and `mypy --strict` (`src/python/pyproject.toml`). Java compiles at `maven.compiler.release` 27. TypeScript compiles with `tsc` and the Rust/WebAssembly crate with `cargo build`. A change that breaks these builds is not accepted. Follow the style of the surrounding module.
- **Tests are required for new functionality.** Add tests with any new feature and any bug fix, in the language you change, and run them as described in [docs/TESTING.md](docs/TESTING.md). A change that touches a shared contract needs the matching test or conformance vector in both .NET and Java. Pull requests that add behavior without tests are asked to add them.
- **Continuous integration must pass.** Every pull request runs the build, test, static analysis (CodeQL), generated-files and security-penetration workflows in `.github/workflows`.
- **Versioning.** A change that can break a working host follows the [versioning rule](docs/VERSIONING.md). List it under **Breaking** in the changelog with migration steps.
- **Dependencies.** Pin versions, prefer well-maintained libraries, and do not add a dependency with a known unfixed advisory. Dependabot opens weekly update pull requests for every ecosystem.
- **Release notes.** Add a `CHANGELOG.md` entry for any user-visible change. A change that fixes a publicly known vulnerability, in Foundgine or in a dependency, names its advisory identifier (CVE, GHSA or RUSTSEC) in that entry.
