#!/usr/bin/env bash
# Needs Docker (Postgres only), the .NET 10 SDK and python3 (stdlib only).
#   ./run.sh [seed] [cases]   start Postgres (schema + random seed), run both apps, run the randomised parity test
set -euo pipefail
cd "$(dirname "$0")"
python3 tools/seed.py --out db/seed.sql          # default seed; regenerate with another seed for another data shape
docker compose down -v >/dev/null 2>&1 || true
docker compose up -d --wait
dotnet build -v q Foundgine.Shop HotChocolate.Shop
pids=(); trap 'kill "${pids[@]}" 2>/dev/null || true' EXIT
dotnet run --no-build --project Foundgine.Shop    --urls http://localhost:5001 >/tmp/perf-foundgine.log 2>&1 & pids+=($!)
dotnet run --no-build --project HotChocolate.Shop --urls http://localhost:5002 >/tmp/perf-hotchocolate.log 2>&1 & pids+=($!)
for u in 5001 5002; do for _ in $(seq 60); do curl -s -o /dev/null "http://localhost:$u/graphql" && break; sleep 1; done; done
python3 tools/parity.py http://localhost:5001 http://localhost:5002 --seed "${1:-1}" --cases "${2:-60}"
