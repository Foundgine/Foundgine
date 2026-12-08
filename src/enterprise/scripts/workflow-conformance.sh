#!/usr/bin/env bash
# Runs the shared workflow conformance fixture in Java and in C#, then diffs the two outputs line by line.
# Both runners also load the real vocabularies (and any generated *.workflow-model.v1.json) and print a SHA-256 of what
# they read, so a difference in reading real documents shows up as a diff too.
#   scripts/workflow-conformance.sh              both, then compare
#   scripts/workflow-conformance.sh --java       Java only (needs a JDK 21)
#   scripts/workflow-conformance.sh --dotnet     C# only (needs the .NET SDK)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FIXTURE="$ROOT/foundgine/conformance/workflow-stitching.v1.json"
FILES=("$ROOT/contracts/semantic/erp.vocabulary.v1.json" "$ROOT/contracts/semantic/crm.vocabulary.v1.json")
for f in "$ROOT"/foundgine/generated/*.workflow-model.v1.json; do [ -e "$f" ] && FILES+=("$f"); done
MODE="${1:-both}"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

run_java() {
  local src="$ROOT/../java/foundgine-workflow/src"
  if command -v javac >/dev/null 2>&1; then
    javac -Xlint:all -d "$OUT/classes" $(find "$src" -name '*.java')
  else
    java "$ROOT/scripts/JavaBuild.java" "$OUT/classes" "$src/main/java" "$src/test/java"   # no javac on PATH: the in-process compiler
  fi
  java -cp "$OUT/classes" com.foundgine.workflow.ConformanceRunner "$FIXTURE" "${FILES[@]}" | tee "$OUT/java.txt"
}

# The Java adapter reads CRM from the published vocabulary; C# compiles it from CrmModel. Compare the two on what planning
# uses. Needs run_java first (classes) and the generator's output; skipped, loudly, until that file exists.
run_drift() {
  local compiled="$ROOT/foundgine/generated/crm.workflow-model.v1.json"
  if [ ! -e "$compiled" ]; then
    echo "DRIFT crm: skipped, $compiled does not exist (run foundgine/tools/GenerateWorkflowMetadata)"
    return 0
  fi
  java -cp "$OUT/classes" com.foundgine.workflow.DriftCheck crm "$ROOT/contracts/semantic/crm.vocabulary.v1.json" "$compiled"
}

run_dotnet() {
  dotnet run --project "$ROOT/foundgine/tests/Foundgine.Workflow.Conformance" -- "$FIXTURE" "${FILES[@]}" | tee "$OUT/dotnet.txt"
}

case "$MODE" in
  --java) run_java; run_drift ;;
  --dotnet) run_dotnet ;;
  both)
    java_status=0; dotnet_status=0
    run_java || java_status=$?
    drift_status=0
    run_drift || drift_status=$?
    run_dotnet || dotnet_status=$?
    if diff "$OUT/java.txt" "$OUT/dotnet.txt" >"$OUT/diff.txt"; then echo "Java and C# produced identical output."
    else echo "Java and C# differ:"; cat "$OUT/diff.txt"; exit 1; fi
    [ "$java_status" -eq 0 ] && [ "$dotnet_status" -eq 0 ] && [ "$drift_status" -eq 0 ] ;;
  *) echo "usage: $0 [--java|--dotnet]" >&2; exit 2 ;;
esac
