#!/usr/bin/env bash
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ONLY=()
SKIP_DOTNET=0
SKIP_JAVA=0
while (($#)); do
  case "$1" in
    --only) ONLY+=("$2"); shift 2 ;;
    --skip-dotnet) SKIP_DOTNET=1; shift ;;
    --skip-java) SKIP_JAVA=1; shift ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done
NAMES=(Customer360 coffee-beanery high-assurance-banking mapping-benchmark product-catalog shop-comparison supply-chain supply-chain-benchmark)
if ((${#ONLY[@]})); then
  SELECTED=()
  for n in "${NAMES[@]}"; do for o in "${ONLY[@]}"; do [[ "$n" == "$o" ]] && SELECTED+=("$n"); done; done
  NAMES=("${SELECTED[@]}")
fi
FAILED=()
run() {
  local label="$1"; shift
  echo -e "\n== $label"
  "$@"
  local rc=$?
  if ((rc)); then echo "FAIL: $label (exit $rc)" >&2; FAILED+=("$label"); else echo "PASS: $label"; fi
}
for n in "${NAMES[@]}"; do
  if [[ "$n" == "shop-comparison" ]]; then
    run "$n / YAML-first runtime source generation" python "$ROOT/codegen/input/shop-comparison/generator/generate_runtime.py" --check
  fi
  d="$ROOT/codegen/output/$n"
  [[ -d "$d" ]] || { echo "SKIP $n (no generated output)"; continue; }
  if (( ! SKIP_DOTNET )); then
    if [[ "$n" == Customer360 ]]; then
      run "$n / C# federation tests" dotnet test "$d/csharp/shared/Foundgine.Federation.Tests/Foundgine.Federation.Tests.csproj"
      run "$n / C# scenario tests" dotnet run --project "$d/tests/csharp/ScenarioTests.csproj"
    else
      run "$n / C# contract tests" dotnet run --project "$d/tests/csharp/ScenarioTests.csproj"
    fi
  fi
  if (( ! SKIP_JAVA )); then
    if [[ "$n" == Customer360 ]]; then
      echo "BLOCKED $n / Java scenario tests: ScenarioTests.java has no generated Java test-project/Maven wiring to compile it against src/federation/java and the generated catalog."
      FAILED+=("$n / Java scenario tests (missing Java federation project)")
    else
      classes="$d/tests/java/classes"
      rm -rf "$classes"; mkdir -p "$classes"
      mapfile -t sources < <(find "$d/java" -name '*.java' -type f)
      sources+=("$d/tests/java/ScenarioTests.java")
      if javac -d "$classes" "${sources[@]}"; then
        pkg="$(grep -m1 '^package ' "$d/tests/java/ScenarioTests.java" | sed -E 's/^package ([^;]+);/\1/')"
        run "$n / Java contract tests" java -cp "$classes" "$pkg.ScenarioTests"
      else
        FAILED+=("$n / Java contract tests (compile)")
      fi
    fi
  fi
done
if ((${#FAILED[@]})); then printf '\nFAILED:\n'; printf ' - %s\n' "${FAILED[@]}"; exit 1; fi
echo -e '\nAll selected generated tests passed.'
