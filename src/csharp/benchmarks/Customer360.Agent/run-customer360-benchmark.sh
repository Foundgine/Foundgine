#!/usr/bin/env bash
# Customer360 cost benchmark: validate, start the domains, run every arm on the same scenarios (rotating order), price the results.
# Usage: run-customer360-benchmark.sh [--repeats N] [--out DIR] [--skip-llm] [--skip-servers] [--no-build] [--skip-java] [--warmup N]
#   --skip-llm      run only the arms that call no model (foundgine, web-api-deterministic); no model endpoint or prices needed
#   --skip-servers  use domain hosts that are already running on 4801-4804
# Needs: .NET 10 SDK, and JDK 21 with Maven for the Java arms unless --skip-java is given. For the MAF arms also CUSTOMER360_MODEL_BASE_URL, CUSTOMER360_MODEL, optional CUSTOMER360_MODEL_API_KEY.
# Fills nothing in for you: Costing/cost-config.yaml must hold sourced model prices and infrastructure rates, or the report refuses to run.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../../../.." && pwd)"
PROJECT="$HERE/Customer360.Agent.csproj"
CLI="$ROOT/codegen/output/Customer360/csharp/shared/Foundgine.Federation.Cli/Foundgine.Federation.Cli.csproj"
export CUSTOMER360_DEFINITIONS_ROOT="${CUSTOMER360_DEFINITIONS_ROOT:-$ROOT/codegen/input/Customer360/definitions}"

REPEATS=1; SKIP_LLM=0; SKIP_SERVERS=0; NO_BUILD=0; SKIP_JAVA=0; export CUSTOMER360_WARMUP=1; SECONDS=0
OUT="$HERE/artifacts/customer360/$(date -u +%Y%m%dT%H%M%SZ)"
while [ $# -gt 0 ]; do
  case "$1" in
    --repeats) REPEATS="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --skip-llm) SKIP_LLM=1; shift ;;
    --skip-servers) SKIP_SERVERS=1; shift ;;
    --no-build) NO_BUILD=1; shift ;;
    --skip-java) SKIP_JAVA=1; shift ;;
    --warmup) CUSTOMER360_WARMUP="$2"; shift 2 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
case "$REPEATS" in ''|*[!0-9]*|0) echo "--repeats must be a positive integer" >&2; exit 2 ;; esac

# Same host-owned caller for every arm (development tokens from dev-callers.yaml).
export CUSTOMER360_CALLER_TOKEN="${CUSTOMER360_CALLER_TOKEN:-dev-analyst-token}"
export CUSTOMER360_SUBJECT_ID="${CUSTOMER360_SUBJECT_ID:-benchmark-analyst}"
export CUSTOMER360_TENANT_ID="${CUSTOMER360_TENANT_ID:-dev-tenant}"
export CUSTOMER360_CALLER_ROLES="${CUSTOMER360_CALLER_ROLES:-crm.read finance.read commerce.read support.read}"

if [ "$SKIP_JAVA" -eq 0 ]; then ARMS+=("java:foundgine|foundgine-java" "java:web-api|web-api-deterministic-java"); fi
CLASSES="$HERE/artifacts/java-read-classes"
WALL=$'| Run | Arm | Process wall-clock s |\n| --- | --- | --- |'

PIDS=()
cleanup() { for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null; done; }
trap cleanup EXIT
fail() { echo "FAILED: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }

# Arms: flag|arm id as written in the results file
ARMS=("--run-foundgine|foundgine" "--run-web-api|web-api-deterministic")
if [ "$SKIP_LLM" -eq 0 ]; then ARMS+=("--run-maf-agent|maf-agent" "--run-maf-workflow|maf-workflow"); fi

# Fail before spending anything: the cost report needs sourced prices and an infrastructure rate for every arm.
step "Preflight"
CONFIG="${CUSTOMER360_COST_CONFIG_SOURCE:-$HERE/Costing/cost-config.yaml}"  # the file the report reads is the built copy; rebuild after editing
[ -f "$CONFIG" ] || fail "missing $CONFIG"
for entry in "${ARMS[@]}"; do
  id="${entry#*|}"
  grep -Eq "^[[:space:]]*-[[:space:]]*arm:[[:space:]]*$id[[:space:]]*$" "$CONFIG" || fail "cost-config.yaml has no infrastructure rate for arm '$id'"
done
if [ "$SKIP_LLM" -eq 0 ]; then
  grep -Eq "^[[:space:]]*-[[:space:]]*model:" "$CONFIG" || fail "cost-config.yaml has no model price (needs priceSource and priceDate)"
  [ -n "${CUSTOMER360_MODEL_BASE_URL:-}" ] && [ -n "${CUSTOMER360_MODEL:-}" ] || fail "set CUSTOMER360_MODEL_BASE_URL and CUSTOMER360_MODEL (or use --skip-llm)"
fi
echo -n "preflight ok; arms:"; for entry in "${ARMS[@]}"; do echo -n " ${entry#*|}"; done; echo

if [ "$NO_BUILD" -eq 0 ]; then
  step "Build"
  dotnet build "$PROJECT" -c Release --nologo -v q || fail "benchmark build"
  [ "$SKIP_SERVERS" -eq 1 ] || dotnet build "$CLI" -c Release --nologo -v q || fail "federation host build"
fi
RUN=(dotnet run --no-build -c Release --project "$PROJECT" --)

if [ "$SKIP_JAVA" -eq 0 ]; then
  # Maven builds the federation and lists its libraries (Jackson); javac then compiles the benchmark against them.
  FEDERATION="$ROOT/codegen/output/Customer360/java/shared/customer360-federation"
  if [ "$NO_BUILD" -eq 0 ]; then
    mvn -q -f "$ROOT/codegen/output/Customer360/java/pom.xml" -pl shared/customer360-federation -am package dependency:build-classpath -DskipTests -Dmdep.outputFile=target/read-bench.cp || fail "Java build (mvn)"
  fi
  SEP=':'; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=';' ;; esac
  CP="$CLASSES$SEP$FEDERATION/target/classes$SEP$(cat "$FEDERATION/target/read-bench.cp")" || fail "Java classpath missing; run without --no-build"
  if [ "$NO_BUILD" -eq 0 ]; then
    javac -nowarn -encoding utf8 -d "$CLASSES" -cp "$CP" "$HERE/java/ReadBench.java" || fail "Java benchmark build"
  fi
fi

step "Validation gates"
for flag in --validate-scenarios --validate-authorization --validate-authorization-parity --validate-cost --validate-lexicon; do
  "${RUN[@]}" "$flag" > /dev/null || fail "$flag"
  echo "ok $flag"
done

mkdir -p "$OUT/logs"
if [ "$SKIP_SERVERS" -eq 0 ]; then
  step "Starting domain hosts"
  for pair in crm:4801 finance:4802 support:4803 commerce:4804; do
    d="${pair%%:*}"; port="${pair##*:}"
    dotnet run --no-build -c Release --project "$CLI" -- serve "$CUSTOMER360_DEFINITIONS_ROOT" --domain "$d" > "$OUT/logs/$d.log" 2>&1 &
    PIDS+=("$!")
    for _ in $(seq 1 60); do (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null && break; kill -0 "${PIDS[-1]}" 2>/dev/null || fail "$d host exited; see $OUT/logs/$d.log"; sleep 1; done
    (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null || fail "$d host did not open port $port"
    echo "$d up on $port"
  done
fi

step "Running arms ($REPEATS repeat(s), rotating order)"
FILES=()
n="${#ARMS[@]}"
for r in $(seq 1 "$REPEATS"); do
  for k in $(seq 0 $((n - 1))); do
    entry="${ARMS[$(( (k + r - 1) % n ))]}"; flag="${entry%%|*}"; id="${entry#*|}"
    file="$OUT/run-$r-$id.json"
    echo "repeat $r: $id"
    start=$(date +%s.%N)
    case "$flag" in
      java:*) java -cp "$CP" ReadBench "$CUSTOMER360_DEFINITIONS_ROOT" "$HERE" "${flag#java:}" > "$file" 2> "$OUT/logs/run-$r-$id.err"; code=$? ;;
      *) "${RUN[@]}" "$flag" > "$file" 2> "$OUT/logs/run-$r-$id.err"; code=$? ;;
    esac
    seconds=$(awk -v a="$start" -v b="$(date +%s.%N)" 'BEGIN { printf "%.2f", b - a }')
    echo "  elapsed $seconds s"
    WALL+=$'\n'"| $r | $id | $seconds |"
    # 6 = some scenario was scored incorrect; that is a result, not a failure to run. Anything else aborts the benchmark.
    { [ "$code" -eq 0 ] || [ "$code" -eq 6 ]; } || fail "$id exited $code; see $OUT/logs/run-$r-$id.err"
    FILES+=("$file")
  done
done

step "Cost report"
"${RUN[@]}" --cost-report "${FILES[@]}" > "$OUT/cost-report.md" || fail "cost report refused (missing usage, price or rate); nothing is published"
printf '\n%s\n\nWhole benchmark elapsed: %s s (build, host start and every arm).\n' "$WALL" "$SECONDS" >> "$OUT/cost-report.md"
cat "$OUT/cost-report.md"
echo; echo "Results and report: $OUT"
