# Scaffolder checkpoint 1

Adds `templates/workspace/` (Customer/Order sample domain, PostgreSQL asset, evidence, service, workflow and composition),
`tools/foundgine_init.py` (reference for menu option 1: prompts, `--path --lang --name --yes --dry-run`, temp-folder-then-move),
`tools/check_workspace_yaml.py` and `tools/verify-scaffolder-checkpoint1.sh`.

Verify: `pip install pyyaml jsonschema && sh tools/verify-scaffolder-checkpoint1.sh`

## Verified here
Schema and semantic checks pass and the platform compiler emits 24 artifacts (service, workflow and stitching include the sample)
with an identical fingerprint for C#, Java and both, and on re-compile (`--check`). Non-empty folders are refused.

## Not verified
No .NET or Java 27 was available, so nothing was built or run with `dotnet` or `mvn`. The .NET tool and Maven plugin do not exist yet:
`foundgine_init.py` is the behavioural reference they must match. The YAML compilers in C# and Java were not run against the template.

## Deviations from the plan
- The YAML layout follows the repository's real format: a root file with an `include` list (`definitions/foundgine.root.yaml`),
  `models/` and `integrations/` per domain, and `definitions/platform/` for the workflow, service, evidence and composition.
- `foundgine.yaml` records languages and opt-in `features` (api: rest, graphql, mcp; workflow: temporal; providers and extensions off by default).
  gRPC, SOAP and OData have no runtime in the repository and are not offered.
- The compiler warns that the PostgreSQL adapter is preview and that connections declare no authentication; both are expected.
