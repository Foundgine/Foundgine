#!/usr/bin/env sh
# Checkpoint 2: unit tests for option 2 (generation, lock file, safe regeneration) plus the checkpoint 1 YAML checks.
# Optional: if tree-sitter-c-sharp is installed, also parses every generated .cs file. Needs: python3, pyyaml, jsonschema.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
(cd "$ROOT/tools" && python3 -m unittest test_scaffolder test_spec_workspace -v 2>&1 | tail -4)
sh "$ROOT/tools/verify-scaffolder-checkpoint1.sh" 2>&1 | grep -v '^WARNING'
if python3 -c "import tree_sitter_c_sharp" 2>/dev/null; then
  TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
  python3 "$ROOT/tools/foundgine_init.py" --path "$TMP/shop" --lang csharp --yes --generate >/dev/null
  python3 - "$TMP/shop" <<'PY'
import pathlib, sys, tree_sitter_c_sharp as cs
from tree_sitter import Language, Parser
parser, bad = Parser(Language(cs.language())), 0
for f in sorted(pathlib.Path(sys.argv[1]).rglob("*.cs")):
    def has_error(n): return n.type == "ERROR" or n.is_missing or any(has_error(c) for c in n.children)
    if has_error(parser.parse(f.read_bytes()).root_node): print("syntax error:", f); bad += 1
print("C# syntax check:", "FAIL" if bad else "ok (syntax only, nothing was compiled)"); sys.exit(bad)
PY
else
  echo "C# syntax check skipped (pip install tree-sitter tree-sitter-c-sharp)"
fi
