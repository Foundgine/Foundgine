#!/usr/bin/env sh
# Platform foundation: regenerate the committed platform artifacts (--regenerate) or check them, then run the test suite.
# The platform examples are samples: their YAML is codegen/input/<name>/definitions and their platform JSON is
# codegen/output/<name>/platform (written by codegen/generate.py together with the typed C#/Java).
set -eu
cd "$(dirname "$0")"
export PYTHONPATH="$PWD/compiler${PYTHONPATH:+:$PYTHONPATH}"
GENERATE_CONTRACTS=../../codegen/generate_contracts.py
if [ "${1:-}" = "--regenerate" ]; then
  python3 tools/write_schemas.py
  python3 tools/write_registries.py
  python3 "$GENERATE_CONTRACTS" --only product-catalog --only supply-chain
fi
python3 "$GENERATE_CONTRACTS" --check --only product-catalog --only supply-chain
if [ "${1:-}" = "--compile-only" ] || [ "${2:-}" = "--compile-only" ]; then
  exit 0
fi
# Run each module in a fresh interpreter. The compiler tests deliberately build large registry graphs;
# process isolation prevents state retained by one test module from affecting another and keeps failures local.
for test_file in tests/test_*.py; do
  test_module=$(basename "$test_file" .py)
  echo "== $test_module =="
  PYTHONPATH="$PWD/tests:$PWD/compiler${PYTHONPATH:+:$PYTHONPATH}" python3 -m unittest "$test_module"
done
