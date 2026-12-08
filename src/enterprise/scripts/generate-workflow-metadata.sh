#!/usr/bin/env bash
# Regenerate foundgine/generated/*.g.cs from the fluent models; pass --check to fail on drift instead of writing.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
dotnet run --project "$ROOT/foundgine/tools/GenerateWorkflowMetadata" -- "$ROOT" "$@"
