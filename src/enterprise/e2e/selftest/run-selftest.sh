#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
python3 e2e/selftest/run_selftest.py
