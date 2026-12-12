#!/usr/bin/env sh
# Regenerate everything:  sh codegen/generate.sh        Verify only:  sh codegen/generate.sh --check
set -eu
PY=$(command -v python3 || command -v python)
exec "$PY" "$(dirname "$0")/generate.py" "$@"
