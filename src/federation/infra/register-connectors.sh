#!/bin/sh
# Registers (or updates) the generated Debezium outbox connectors (codegen/output/<set>/sync/debezium/*.json) with Kafka Connect.
# The tables must exist first: run `sh src/federation/python/run.sh migrate` before registering.
#   sh src/federation/infra/register-connectors.sh [connect-url]   (default http://127.0.0.1:${FEDERATION_CONNECT_PORT:-58083})
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
CONNECT=${1:-http://127.0.0.1:${FEDERATION_CONNECT_PORT:-58083}}
for file in "$HERE"/../../../codegen/output/${FOUNDGINE_DEFINITION_SET:-Customer360}/sync/debezium/*.json; do
  name=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["name"])' "$file")
  python3 -c 'import json,sys; print(json.dumps(json.load(open(sys.argv[1]))["config"]))' "$file" |
    curl -fsS -X PUT -H "Content-Type: application/json" --data-binary @- "$CONNECT/connectors/$name/config" >/dev/null
  echo "registered $name"
done
curl -fsS "$CONNECT/connectors?expand=status" | python3 -c '
import json, sys
for name, info in sorted(json.load(sys.stdin).items()):
    print(name, info["status"]["connector"]["state"])'
