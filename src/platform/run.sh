#!/usr/bin/env sh
# Platform foundation: regenerate committed artifacts (--regenerate) or check them, then run the test suite.
set -eu
cd "$(dirname "$0")"
export PYTHONPATH="$PWD/compiler${PYTHONPATH:+:$PYTHONPATH}"
EXAMPLE=../../codegen/samples/platform-examples/product-catalog
V1=../conformance/configuration/valid/customer-integration.yaml
SUPPLY=../../codegen/samples/platform-examples/supply-chain
SUPPLY_V1=../../codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml
if [ "${1:-}" = "--regenerate" ]; then
  python3 tools/write_schemas.py
  python3 tools/write_registries.py
  rm -rf "$EXAMPLE/generated" "$SUPPLY/generated"
  (cd compiler && python3 -m foundgine_platform compile "../$EXAMPLE" --v1 "../$V1" --out "../$EXAMPLE/generated")
  (cd compiler && python3 -m foundgine_platform compile "../$SUPPLY" --v1-bind "../$SUPPLY_V1" --out "../$SUPPLY/generated")
fi
(cd compiler && python3 -m foundgine_platform compile "../$EXAMPLE" --v1 "../$V1" --out "../$EXAMPLE/generated" --check)
(cd compiler && python3 -m foundgine_platform compile "../$SUPPLY" --v1-bind "../$SUPPLY_V1" --out "../$SUPPLY/generated" --check)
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
