#!/usr/bin/env bash
# Generated. Starts SupplyChain locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
#   bash up.sh [--no-build]     logs: run/logs/<service>.log     stop: bash down.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
. ./env.sh
docker compose up -d --wait
echo "== Kafka topics"
create() { name=$1; parts=$2; rf=$3; shift 3; cfg=""; for c in "$@"; do cfg="$cfg --config $c"; done
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists \
    --topic "$name" --partitions "$parts" --replication-factor "$rf" $cfg >/dev/null; }
  create foundgine.api.compliance-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.compliance-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.compliance-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.logistics-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.logistics-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.logistics-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.procurement-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.procurement-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.procurement-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.supplier-health-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.supplier-health-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
[ "${1:-}" = "--no-build" ] || bash ./build.sh
mkdir -p logs pids
start() { id=$1; shift; echo "== starting $id"; "$@" >"logs/$id.log" 2>&1 & echo $! >"pids/$id.pid"; }
wait_port() { i=0; until (exec 3<>/dev/tcp/127.0.0.1/$1) 2>/dev/null; do i=$((i+1)); [ $i -gt 60 ] && { echo "port $1 did not open; see logs/" >&2; exit 1; }; sleep 1; done; }
start procurement-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/procurement-api exec:java
start logistics-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/logistics-api exec:java
start compliance-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/compliance-api exec:java
wait_port 4861
wait_port 4862
wait_port 4863
start supplier-health-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/supplier-health-api exec:java -Dexec.args="worker --temporal $FOUNDGINE_TEMPORAL"


echo "up: owner APIs procurement-api:4861, logistics-api:4862, compliance-api:4863; Temporal UI http://localhost:8851"
