#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

RESULTS="${YAML_PIPELINE_RESULTS_DIR:-artifacts/yaml-pipeline}"
mkdir -p "$RESULTS/csharp" "$RESULTS/java"

need() { command -v "$1" >/dev/null 2>&1 || { echo "ERROR: required command '$1' not found" >&2; exit 2; }; }
need python3
need dotnet
need mvn

python3 - <<'PY'
import sys
if sys.version_info < (3, 10):
    raise SystemExit("Python 3.10 or newer is required")
PY
python3 -m venv "$RESULTS/.venv"
PYTHON="$RESULTS/.venv/bin/python"
"$PYTHON" -m pip install -r tools/yaml-pipeline/requirements.txt
"$PYTHON" tools/yaml-pipeline/validate_contract.py

DOTNET_VERSION="$(dotnet --version)"
case "$DOTNET_VERSION" in 10.*) ;; *) echo "ERROR: .NET SDK 10.x required; found $DOTNET_VERSION" >&2; exit 2;; esac

dotnet test src/csharp/tests/Foundgine.Configuration.Tests/Foundgine.Configuration.Tests.csproj \
  --configuration Release \
  --logger "trx;LogFileName=foundgine-yaml-csharp.trx" \
  --results-directory "$RESULTS/csharp"
dotnet test src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Tests/Foundgine.SupplyChain.Advanced.Tests.csproj \
  --configuration Release \
  --logger "trx;LogFileName=foundgine-yaml-advanced-csharp.trx" \
  --results-directory "$RESULTS/csharp"
dotnet run --project src/enterprise/foundgine/tests/Foundgine.Workflow.CompilerChecks/Foundgine.Workflow.CompilerChecks.csproj \
  --configuration Release
dotnet run --project src/enterprise/foundgine/tools/GenerateWorkflowMetadata/GenerateWorkflowMetadata.csproj \
  --configuration Release -- "$RESULTS/enterprise-workflow"

JAVA_VERSION="$(java -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java.specification.version/ {print $2; exit}')"
if [[ "$JAVA_VERSION" != "27" ]]; then
  echo "ERROR: Java 27 required; found ${JAVA_VERSION:-unknown}" >&2
  exit 2
fi
mvn --version

mvn -f src/java/pom.xml \
  --batch-mode --no-transfer-progress --errors \
  -Drevision=3.4.6 \
  -pl foundgine-runtime,samples/foundgine-supply-chain-advanced -am \
  -Dtest='FoundgineYaml*Test,YamlConfigurationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test

"$PYTHON" tools/yaml-pipeline/verify_reports.py --csharp "$RESULTS/csharp" --java-root src/java
printf '\nYAML pipeline: PASS (contract preflight + C# + Java runtime suites)\n'
printf 'Reports: %s\n' "$RESULTS"
