#!/usr/bin/env bash
# Builds and tests the C# Temporal adapter, its worker host and its tests. Needs the .NET SDK, the Foundgine packages in
# nuget-local (scripts/pack-foundgine.sh) (the Runtime claim-scopes accessor is already part of src/csharp/Foundgine.Runtime in this repo), and network access
# for Temporalio's time-skipping test server. Not part of ci.yml: the generator needs the patched runtime.
#   scripts/foundgine-temporal-adapter.sh           generate metadata, build adapter + worker, run the adapter tests
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/scripts/generate-workflow-metadata.sh"
dotnet build "$ROOT/foundgine/temporal-adapter-worker/Foundgine.Workflow.Temporal.Worker.csproj"
dotnet test "$ROOT/foundgine/tests/Foundgine.Workflow.Temporal.Tests/Foundgine.Workflow.Temporal.Tests.csproj"
