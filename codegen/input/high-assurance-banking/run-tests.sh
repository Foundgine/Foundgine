#!/usr/bin/env sh
set -eu
exec "$(dirname "$0")/../../run-tests.sh" --only "high-assurance-banking" "$@"
