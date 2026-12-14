# Scaffolder checkpoint 2b: the .NET tool

Adds `src/csharp/Foundgine.Cli` (`foundgine init`, `foundgine generate`) and `tools/test_dotnet_cli.py`.
The templates under `/templates` are embedded, so the tool and the Python reference share one source.

Verify: `dotnet pack src/csharp/Foundgine.Cli -o out && dotnet tool install Foundgine.Cli --version 3.4.8 --tool-path out/tool --source out`,
then `FOUNDGINE_CLI=$PWD/out/tool/foundgine python3 tools/test_dotnet_cli.py` (needs `pyyaml`; `--source` must also offer YamlDotNet).

## Verified
Built (warnings as errors), packed and installed on the .NET 10 SDK, on Linux, with YamlDotNet 16.3.0 compiled from source because
nuget.org was not reachable. 5 parity tests: identical files and `foundgine.lock` for csharp, java and both; re-run, edited file and
`--force`; dry run; `--from` a zip; unsafe zip path and non-empty folder refused.

## Not verified
Restore from nuget.org, Windows and macOS, and the interactive prompts.

## Open
The tool takes its version from the repository (3.4.8) while generated workspaces reference Foundgine 3.5.0; both align at the release.
**Not in `Foundgine.sln` on purpose:** `.github/workflows/csharp-build.yml` packs the solution and fails unless exactly four packages come out.
Publishing the tool means adding it to the solution and to `expected_packages` there, or packing it in its own step.
Still to do: database work and REST/GraphQL/MCP/Temporal endpoints (checkpoint 3), Java generation and the Maven plugin (checkpoint 4), CI.
