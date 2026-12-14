# Scaffolder checkpoint 2

Adds menu option 2 for .NET: `tools/foundgine_generate.py` (reference behaviour), `templates/projects/dotnet/` (solution, Definitions, Api, Tests),
`tools/test_scaffolder.py` (11 tests) and `tools/verify-scaffolder-checkpoint2.sh`. Option 1 now offers to run option 2 (`--generate` for CI).

Verify: `pip install pyyaml jsonschema && sh tools/verify-scaffolder-checkpoint2.sh`

## What a generated .NET workspace contains
- `Shop.Definitions`: embeds `definitions/` and compiles it with the existing Foundgine YAML compilers (`Generated/ShopDefinitions.cs`).
- `Shop.Api`: registers the model with an explicit **deny-all** policy (`Authorization/DenyAllAuthorizationPolicy.cs`; `AddFoundgine(model)` would
  default to allow-all) and serves `GET /health` and `GET /catalog` (model names, fields, relationships; no business data).
- `Shop.Tests`: generated contract tests (counts taken from the YAML) and your own `ApiTests.cs` (health, catalog, deny-all).

## Regeneration rules (tested)
Files under `Generated/` are rewritten when the YAML or template changes and recorded by hash in `foundgine.lock`. If you edit one it is reported and
left alone unless `--force`. Every other file is written once and never touched again; deleting it recreates it. A second run changes nothing.

## Verified here
The 11 tests pass; checkpoint 1 checks still pass; all six generated `.cs` files parse (syntax only) and the XML project files are well-formed.
Member and namespace names used by the C# were checked against the repository source.

## Fixed after first compiling the output (2026-12-15)
- The `Generated/` templates were missing from the repository; they were rewritten.
- MSBuild read `.root` in `foundgine.root.yaml` as a culture and moved it to a satellite assembly: `WithCulture="false"`.
- `/health` and `/catalog` returned 500 because `SemanticModel` is not registered for injection.
- `ApiTests.cs` did not compile: `CanWriteEntity` is an interface default member.

## Not verified
Built on the .NET 10 SDK against the repository's Core and Runtime **source**, with YamlDotNet 16.3.0 compiled from source, because nuget.org
was not reachable. The API was started and `/health` and `/catalog` answered; the two generated contract tests and the policy test ran against a
stand-in for xUnit. Still open: restore from a NuGet feed (`Foundgine.Runtime` 3.5.0 is not released), the real xUnit run, and the two
`WebApplicationFactory` tests.

## Scope moved to checkpoint 3
REST gateway, GraphQL, MCP and Temporal endpoints are **not** wired yet. Each needs authentication and an execution provider, and the EF Core
provider needs generated entities, which the YAML does not produce. They arrive with the database work, where they can be tested end to end.
Java generation (checkpoint 4) is reported and skipped.

## Deviation from the plan
The plan builds the projects with `dotnet new` and edits them. The generator writes the files directly, because `dotnet new` could not run here and
direct rendering keeps output deterministic. The .NET tool may still call `dotnet new` if you prefer; the file set is the contract.

## Website: choose the output (2026-12-15)
The app generator page (`/spec-form/`) now asks what it should give you:
- **Generate all the projects** (default): a workspace .zip built in the browser (`foundgine.yaml`, `definitions/`, `dotnet/` with Definitions, Api and Tests, `foundgine.lock`).
  `docs-site/assets/spec-workspace.js` ports `foundgine init --from` + `foundgine generate`; templates are embedded by `tools/build-spec-templates.py` into `spec-templates.js` (rerun it after changing `/templates`).
- **Just the YAML**: the YAML card, with a notice that no code was generated and that it must be run with the repository's codegen (`python codegen/generate_contracts.py`, or `python tools/foundgine_init.py --from ... --generate`).

`tools/test_spec_workspace.py` builds six forms in the browser code and with the Python tools and compares every file byte for byte; it also checks the embedded templates are current. Java is still reported as not generated.

## Template project files are `*.csproj.tmpl` (2026-12-15)
Tools that restore every `*.csproj` in the repository (a CI scan found `templates/projects/dotnet/**/__Name__*.csproj` and failed on the `{{Name}}` tokens)
must not see the templates as projects, so they end in `.tmpl`. The generators (`foundgine_generate.py`, `GenerateCommand.cs`, `spec-workspace.js`) drop the suffix; generated workspaces still get real `.csproj` files.
