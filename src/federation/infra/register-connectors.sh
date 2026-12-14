#!/bin/sh
# Registers (or updates) the generated Debezium outbox connectors (codegen/output/<set>/sync/debezium/*.json) with Kafka Connect.
# The tables must exist first: run `sh src/federation/python/run.sh migrate` before registering.
#   sh src/federation/infra/register-connectors.sh [connect-url]   (default http://127.0.0.1:${FEDERATION_CONNECT_PORT:-58083})
# Uses Python's standard-library HTTP client; no separately installed curl dependency is required.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
CONNECT=${1:-http://127.0.0.1:${FEDERATION_CONNECT_PORT:-58083}}
python3 - "$HERE" "$CONNECT" "${FOUNDGINE_DEFINITION_SET:-Customer360}" <<'PY'
import json
import pathlib
import sys
import urllib.request

here = pathlib.Path(sys.argv[1])
base_url = sys.argv[2].rstrip("/")
definition_set = sys.argv[3]
connector_dir = here / "../../../codegen/output" / definition_set / "sync/debezium"

for path in sorted(connector_dir.glob("*.json")):
    with path.open(encoding="utf-8") as stream:
        connector = json.load(stream)
    name = connector["name"]
    payload = json.dumps(connector["config"]).encode("utf-8")
    request = urllib.request.Request(
        f"{base_url}/connectors/{name}/config",
        data=payload,
        headers={"Content-Type": "application/json"},
        method="PUT",
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        response.read()
    print(f"registered {name}")

request = urllib.request.Request(f"{base_url}/connectors?expand=status")
with urllib.request.urlopen(request, timeout=30) as response:
    statuses = json.load(response)
for name, info in sorted(statuses.items()):
    print(name, info["status"]["connector"]["state"])
PY
