#!/bin/sh
# Customer360 federation sync, end to end: migrate the four service databases, create the topics, seed the owner domains
# (entity + outbox in one transaction), relay the outboxes, consume into CustomerHealth and print the composite rows.
#
#   docker compose -f src/federation/docker-compose.yml up -d
#   sh src/federation/python/run.sh            # Postgres + Kafka (outbox poller relay)
#   sh src/federation/python/run.sh --memory   # Postgres only, in-process transport
#   sh src/federation/python/run.sh --test     # the sync test suite (needs FOUNDGINE_TEST_POSTGRES)
#
# Defaults match docker-compose.yml (FEDERATION_POSTGRES_PORT, FEDERATION_KAFKA_PORT); any FOUNDGINE_SECRET_* already set wins.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
PYTHON=${PYTHON:-python3}
PG_HOST=${FEDERATION_POSTGRES_HOST:-127.0.0.1}
PG_PORT=${FEDERATION_POSTGRES_PORT:-55433}
PG_USER=${FEDERATION_POSTGRES_USER:-foundgine}
PG_PASSWORD=${FEDERATION_POSTGRES_PASSWORD:-foundgine}
dsn() { echo "host=$PG_HOST port=$PG_PORT user=$PG_USER password=$PG_PASSWORD dbname=$1"; }
: "${FOUNDGINE_SECRET_CRM_POSTGRES:=$(dsn crm)}"
: "${FOUNDGINE_SECRET_FINANCE_POSTGRES:=$(dsn finance)}"
: "${FOUNDGINE_SECRET_COMMERCE_POSTGRES:=$(dsn commerce)}"
: "${FOUNDGINE_SECRET_SUPPORT_POSTGRES:=$(dsn support)}"
: "${FOUNDGINE_SECRET_CUSTOMER_HEALTH_POSTGRES:=$(dsn customer_health)}"
export FOUNDGINE_SECRET_CRM_POSTGRES FOUNDGINE_SECRET_FINANCE_POSTGRES FOUNDGINE_SECRET_SUPPORT_POSTGRES \
       FOUNDGINE_SECRET_COMMERCE_POSTGRES \
       FOUNDGINE_SECRET_CUSTOMER_HEALTH_POSTGRES
# The Kafka round-trip test runs only when FOUNDGINE_SECRET_KAFKA_BOOTSTRAP is set explicitly; the other modes default it.
if [ "${1:-}" != "--test" ]; then
  : "${FOUNDGINE_SECRET_KAFKA_BOOTSTRAP:=127.0.0.1:${FEDERATION_KAFKA_PORT:-59092}}"
  export FOUNDGINE_SECRET_KAFKA_BOOTSTRAP
fi
export PYTHONPATH="$HERE${PYTHONPATH:+:$PYTHONPATH}"

"$PYTHON" -c "import psycopg, yaml" 2>/dev/null || {
  echo "missing dependencies: $PYTHON -m pip install -r $HERE/requirements.txt" >&2; exit 2; }

case "${1:-}" in
  --test)
    : "${FOUNDGINE_TEST_POSTGRES:=host=$PG_HOST port=$PG_PORT user=$PG_USER password=$PG_PASSWORD dbname=postgres}"
    export FOUNDGINE_TEST_POSTGRES
    exec "$PYTHON" -m unittest discover -s "$HERE/tests" -v ;;
  --memory) shift; [ $# -eq 0 ] && set -- demo; exec "$PYTHON" -m foundgine_federation_sync --memory "$@" ;;
  "") exec "$PYTHON" -m foundgine_federation_sync demo ;;
  *) exec "$PYTHON" -m foundgine_federation_sync "$@" ;;
esac
