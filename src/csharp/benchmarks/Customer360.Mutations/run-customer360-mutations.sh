#!/usr/bin/env bash
# Mutation half of the Customer360 comparison: ./run-customer360-mutations.sh [--repeats N] [--skip-llm] [--skip-java] [--warmup N]
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repeats=1; warmup=10000; java_half=1; build=(); run=()
while [ $# -gt 0 ]; do
  case "$1" in
    --repeats) repeats="$2"; shift 2 ;;
    --skip-java) java_half=0; shift ;;
    --warmup) warmup="$2"; shift 2 ;;
    --skip-llm) build+=(-p:SkipLlm=true); run+=(--skip-llm); shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
dotnet build "$here/Customer360.Mutations.csproj" -c Release --nologo -v q ${build[@]+"${build[@]}"}
out="$here/artifacts/mutations/$(date -u +%Y%m%dT%H%M%SZ)"
dotnet "$here/bin/Release/net10.0/Customer360.Mutations.dll" --repeats "$repeats" --warmup "$warmup" \
  --out "$out" ${run[@]+"${run[@]}"}
[ "$java_half" = 1 ] || exit 0
root="$(cd "$here/../../../.." && pwd)"
generated="$root/codegen/output/Customer360"
classes="$here/artifacts/java-classes"
javac -nowarn -encoding utf8 -d "$classes" -sourcepath "$generated/java/shared/customer360-federation/src/main/java:$root/src/java/foundgine-core/src/main/java:$root/src/java/foundgine-runtime/src/main/java" "$here/java/MutationBench.java"
java -cp "$classes" MutationBench "$generated/sync/mutation-plan.v1.json" "$here/cases.json" "$out" --repeats "$repeats" --warmup "$warmup" --csharp "$out/results.json"
