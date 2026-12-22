#!/usr/bin/env bash
# Generated. Starts Customer360 locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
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
  create foundgine.api.commerce-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.commerce-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.crm-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.crm-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.crm-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.customer-health-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.customer-health-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.finance-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.finance-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.finance-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.support-api.events 3 1 cleanup.policy=delete retention.ms=604800000
  create foundgine.api.support-api.events.dlq 1 1 cleanup.policy=delete retention.ms=1209600000
  create foundgine.api.support-api.runtime 3 1 cleanup.policy=delete retention.ms=604800000
[ "${1:-}" = "--no-build" ] || bash ./build.sh
mkdir -p logs pids
start() { id=$1; shift; echo "== starting $id"; "$@" >"logs/$id.log" 2>&1 & echo $! >"pids/$id.pid"; }
wait_port() { i=0; until (exec 3<>/dev/tcp/127.0.0.1/$1) 2>/dev/null; do i=$((i+1)); [ $i -gt 60 ] && { echo "port $1 did not open; see logs/" >&2; exit 1; }; sleep 1; done; }
start crm-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/crm-api exec:java
start finance-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/finance-api exec:java
start commerce-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/commerce-api exec:java
start support-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/support-api exec:java
wait_port 4811
wait_port 4812
wait_port 4814
wait_port 4813
start customer-health-api mvn -B -q -f "$HERE/../java/pom.xml" -pl services/customer-health-api exec:java -Dexec.args="worker --temporal $FOUNDGINE_TEMPORAL"
start customer-health-api-mutations mvn -B -q -f "$HERE/../java/pom.xml" -pl services/customer-health-api exec:java -Dexec.args="mutations --port 4819 --temporal $FOUNDGINE_TEMPORAL"
wait_port 4819
echo "up: owner APIs crm-api:4811, finance-api:4812, commerce-api:4814, support-api:4813; mutations http://localhost:4819/api/mutations; Temporal UI http://localhost:8801"
