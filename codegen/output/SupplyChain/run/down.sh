#!/bin/sh
# Generated. Stops the services started by up.sh and the infrastructure. --volumes also deletes the databases and topics.
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
for f in pids/*.pid; do [ -f "$f" ] || continue; kill "$(cat "$f")" 2>/dev/null || true; rm -f "$f"; done
if [ "${1:-}" = "--volumes" ]; then docker compose down -v; else docker compose down; fi
