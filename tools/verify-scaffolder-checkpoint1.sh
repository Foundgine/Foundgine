#!/usr/bin/env sh
# Checkpoint 1: render the workspace template for each language choice, validate the YAML against the v1 schema and
# semantic rules, compile the platform layer (workflow, service, composition) and confirm the output is deterministic.
# Needs: python3, pip install pyyaml jsonschema. Does not need .NET or Java.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd); TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
fp=""
for lang in csharp java both; do
  python3 "$ROOT/tools/foundgine_init.py" --path "$TMP/$lang/shop" --lang "$lang" --yes >/dev/null
  python3 "$ROOT/tools/check_workspace_yaml.py" "$ROOT" "$TMP/$lang/shop"
  out=$(cd "$ROOT/src/platform/compiler" && PYTHONPATH=. python3 -m foundgine_platform compile \
    "$TMP/$lang/shop/definitions/platform" --v1-bind "$TMP/$lang/shop/definitions/foundgine.root.yaml" --out "$TMP/$lang/out" | tail -1)
  (cd "$ROOT/src/platform/compiler" && PYTHONPATH=. python3 -m foundgine_platform compile \
    "$TMP/$lang/shop/definitions/platform" --v1-bind "$TMP/$lang/shop/definitions/foundgine.root.yaml" --out "$TMP/$lang/out" --check >/dev/null)
  this=${out##* }; [ -z "$fp" ] && fp=$this
  [ "$this" = "$fp" ] || { echo "FAIL: fingerprint differs for $lang"; exit 1; }
  echo "$lang: $out"
done
python3 "$ROOT/tools/foundgine_init.py" --path "$TMP/csharp/shop" --lang java --yes >/dev/null 2>&1 && { echo "FAIL: wrote into a non-empty folder"; exit 1; }
echo "PASS: fingerprint identical for all language choices; non-empty folder refused"
