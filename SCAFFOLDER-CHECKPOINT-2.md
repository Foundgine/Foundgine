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

## Not verified
No `dotnet` was available: **nothing was restored, built or run**, and the tests in the generated workspace have never executed.
In particular unconfirmed: that `AddFoundgine` starts with no provider registered, that the `EmbeddedResource` glob produces the resource names the
compiler resolves (`%(RecursiveDir)` handling mirrors the repository sample), and that `Foundgine.Runtime` 3.5.0 exists on a NuGet feed
(it does not until the release). Treat "clean machine builds and tests the output" as still open.

## Scope moved to checkpoint 3
REST gateway, GraphQL, MCP and Temporal endpoints are **not** wired yet. Each needs authentication and an execution provider, and the EF Core
provider needs generated entities, which the YAML does not produce. They arrive with the database work, where they can be tested end to end.
Java generation (checkpoint 4) is reported and skipped.

## Deviation from the plan
The plan builds the projects with `dotnet new` and edits them. The generator writes the files directly, because `dotnet new` could not run here and
direct rendering keeps output deterministic. The .NET tool may still call `dotnet new` if you prefer; the file set is the contract.
