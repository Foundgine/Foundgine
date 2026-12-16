#!/usr/bin/env sh
# Customer360 end to end over Temporal: CRM (C#) + Finance (Java) + Support (C#), API and worker as separate processes.
# Needs Docker, .NET 10, a JDK and Maven, and Python 3 with PyYAML. Run from anywhere in the repository.
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
LOGS=$(mktemp -d)
COMPOSE=src/csharp/Foundgine.Extensions.Temporal/docker-compose.temporal.yml
PIDS=""

cleanup() {
  status=$?
  for pid in $PIDS; do kill "$pid" 2>/dev/null || true; done
  if [ "$status" -ne 0 ]; then tail -n 60 "$LOGS"/*.log; fi
  docker compose -f "$COMPOSE" down >/dev/null 2>&1 || true
}
trap cleanup EXIT

wait_for() { # host port
  python3 -c 'import socket,sys,time
end=time.time()+90
while True:
    try: socket.create_connection((sys.argv[1],int(sys.argv[2])),1).close(); break
    except OSError:
        if time.time()>end: sys.exit("timed out waiting for port "+sys.argv[2])
        time.sleep(1)' "$1" "$2"
}

dotnet build src/federation/csharp/Foundgine.Federation.Cli -c Release
dotnet build src/federation/csharp/Foundgine.Federation.Host -c Release
mvn -B -q -f src/java/pom.xml -pl ../federation/java -am package -DskipTests \
  dependency:build-classpath -Dmdep.outputFile=target/e2e-classpath.txt
JAVA_CP="src/federation/java/target/classes:$(cat src/federation/java/target/e2e-classpath.txt)"

docker compose -f "$COMPOSE" up -d
wait_for 127.0.0.1 7233

CLI=src/federation/csharp/Foundgine.Federation.Cli/bin/Release/net10.0/federation.dll
HOST=src/federation/csharp/Foundgine.Federation.Host/bin/Release/net10.0/Foundgine.Federation.Host.dll
DEFS=codegen/input/Customer360/definitions

dotnet "$CLI" serve "$DEFS" --domain crm >"$LOGS/crm.log" 2>&1 & PIDS="$PIDS $!"
java -cp "$JAVA_CP" com.foundgine.federation.FederationCli serve "$DEFS" --domain finance >"$LOGS/finance.log" 2>&1 & PIDS="$PIDS $!"
dotnet "$CLI" serve "$DEFS" --domain support >"$LOGS/support.log" 2>&1 & PIDS="$PIDS $!"
for port in 4801 4802 4803; do wait_for 127.0.0.1 "$port"; done

export DOTNET_ENVIRONMENT=Development ASPNETCORE_ENVIRONMENT=Development Federation__UseDevelopmentIdentities=true
dotnet "$HOST" worker --urls http://127.0.0.1:0 >"$LOGS/worker.log" 2>&1 & PIDS="$PIDS $!"
dotnet "$HOST" api --urls http://127.0.0.1:4800 >"$LOGS/api.log" 2>&1 & PIDS="$PIDS $!"
wait_for 127.0.0.1 4800

python3 src/federation/tools/e2e_temporal.py http://127.0.0.1:4800
