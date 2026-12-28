#!/usr/bin/env python3
"""Generate codegen/output/<set>/run/: everything needed to build and start the generated project locally.

    run/docker-compose.yml   PostgreSQL (one database per service), Kafka and a Temporal dev server, on ports unique to this set
    run/postgres-init.sql    CREATE DATABASE for every service
    run/env.sh, env.ps1      the FOUNDGINE_* variables the services read (JDBC URLs, Kafka bootstrap, dev operator token, owner URLs)
    run/build.sh, build.ps1  restores the packages and builds (mvn install / dotnet build) the languages that were generated
    run/up.sh, up.ps1        infrastructure, topics, build, owner APIs, then the stitching worker
    run/down.sh, down.ps1    stops the services and the infrastructure (--volumes also deletes the data)
    run/README.md

Everything is derived from sync/sync-plan.v1.json, sync/kafka/topics.v1.json, integration/enterprise.yaml and
integration/dev-callers.yaml; host ports are derived from the set's lowest domain port, so two sets never collide
(definition_sets.py already guarantees that their domain and owner-API ports are disjoint).
Development only: the credentials are the local defaults of the compose file and the static dev tokens.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys

import yaml

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parents[2] / "codegen"))
import definition_sets  # noqa: E402
from foundgine_aot import write_outputs  # noqa: E402

PG_USER = PG_PASSWORD = "foundgine"


def line_endings(name: str, text: str) -> str:
    """LF, except PowerShell scripts: .gitattributes checks *.ps1 out with CRLF, so --check must expect CRLF."""
    text = text.replace("\r\n", "\n")
    return text.replace("\n", "\r\n") if name.endswith(".ps1") else text


def db_name(asset: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", re.sub(r"-postgres$", "", asset)).strip("_")


def env_name(service_id: str) -> str:
    return "FOUNDGINE_" + re.sub(r"[^A-Za-z0-9]+", "_", service_id).upper()


def load(defs: pathlib.Path, rel: str) -> dict:
    return yaml.safe_load((defs / rel).read_text(encoding="utf-8")) or {}


def build_files(defs: pathlib.Path, out: pathlib.Path) -> dict[str, str]:
    name = definition_sets.name_of(defs)
    plan = json.loads((out / "sync/sync-plan.v1.json").read_text(encoding="utf-8"))
    topics = json.loads((out / "sync/kafka/topics.v1.json").read_text(encoding="utf-8"))
    enterprise = load(defs, "integration/enterprise.yaml")
    callers = load(defs, "integration/dev-callers.yaml").get("callers", [])
    ports = sorted(
        int(str(d["endpoint"]).rsplit(":", 1)[-1])
        for d in enterprise.get("domains", [])
        if d.get("endpoint")
    )
    if not ports:
        raise SystemExit(
            f"{name}: enterprise.yaml declares no domain endpoint; cannot derive local ports"
        )
    m = (
        ports[0] % 1000
    )  # 4801 -> 801, 4851 -> 851: unique per set because the domain ports are
    pg, kafka, temporal, ui = 54000 + m, 59000 + m, 7000 + m, 8000 + m
    project = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
    services = plan["services"]
    langs = [l for l in ("java", "csharp") if (out / l).is_dir()]
    operator = next(
        (c["token"] for c in callers if c.get("name") == "operator"),
        "dev-operator-token",
    )
    secret = lambda s: s["database"]["environment"]  # noqa: E731
    owners = {}
    for sv in services:  # owner write API port: the one the generated README / Main declares = domain endpoint port + 10
        dom = next(
            (d for d in enterprise["domains"] if d.get("name") == sv["domain"]), None
        )
        if dom and dom.get("endpoint") and not sv.get("composition"):
            owners[sv["id"]] = (
                int(str(dom["endpoint"]).rsplit(":", 1)[-1])
                + definition_sets.OWNER_PORT_OFFSET
            )
    workers = [sv["id"] for sv in services if sv["id"] not in owners]
    mutations_port = (
        ports[0] + 18
    )  # 4801 -> 4819, the port docs/FEDERATION.md uses; disjoint from the owner APIs (+10..+12)
    mutation_hosts = (
        workers if enterprise.get("mutations") else []
    )  # the stitching service hosts POST /api/mutations

    f: dict[str, str] = {}
    f["postgres-init.sql"] = (
        f"-- One local PostgreSQL server for the {len(services)} service databases of {name}. Each service owns its own database;\n"
        "-- schemas and tables come from the generated migrations (../sync/db/<service>/), applied by the services at start-up.\n"
        + "".join(
            f"CREATE DATABASE {db_name(sv['database']['asset'])};\n" for sv in services
        )
    )
    f[
        "docker-compose.yml"
    ] = f"""# Generated. Local infrastructure for {name} (development only).
#   bash up.sh      starts everything          bash down.sh [--volumes]   stops it
name: foundgine-{project}
services:
  postgres:
    image: postgres:16
    environment: {{ POSTGRES_USER: {PG_USER}, POSTGRES_PASSWORD: {PG_PASSWORD}, POSTGRES_DB: postgres }}
    ports: ["{pg}:5432"]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U {PG_USER}"]
      interval: 2s
      timeout: 5s
      retries: 30
    volumes:
      - postgres-data:/var/lib/postgresql/data
      - ./postgres-init.sql:/docker-entrypoint-initdb.d/001-init.sql:ro
  kafka:
    image: apache/kafka:3.9.0
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,EXTERNAL://:{kafka},CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092,EXTERNAL://127.0.0.1:{kafka}
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT,EXTERNAL:PLAINTEXT
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_INTER_BROKER_LISTENER_NAME: PLAINTEXT
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS: 0
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"   # topics come from ../sync/kafka/topics.v1.json (up.sh creates them)
    ports: ["{kafka}:{kafka}"]
    healthcheck:
      test: ["CMD-SHELL", "/opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092 >/dev/null 2>&1"]
      interval: 5s
      timeout: 10s
      retries: 30
  temporal:   # the stitching worker's workflow engine (Temporal dev server, in-memory)
    image: temporalio/temporal:latest
    command: ["server", "start-dev", "--ip", "0.0.0.0", "--port", "7233", "--ui-port", "8233"]
    ports: ["{temporal}:7233", "{ui}:8233"]
volumes:
  postgres-data:
"""
    exports = [
        ("FOUNDGINE_DEFINITION_SET", name),
        ("FOUNDGINE_SECRET_KAFKA_BOOTSTRAP", f"127.0.0.1:{kafka}"),
        ("FOUNDGINE_OPERATOR_TOKEN", operator),
        ("FOUNDGINE_TEMPORAL", f"localhost:{temporal}"),
    ]
    exports += [
        (
            secret(sv),
            f"jdbc:postgresql://127.0.0.1:{pg}/{db_name(sv['database']['asset'])}?user={PG_USER}&password={PG_PASSWORD}",
        )
        for sv in services
    ]
    exports += [(env_name(i), f"http://localhost:{p}") for i, p in owners.items()]
    f["env.sh"] = (
        "# Generated. Source it:  . ./env.sh   (a variable you already set wins). Development credentials only.\n"
        + "".join(f': "${{{k}:={v}}}"\nexport {k}\n' for k, v in exports)
    )
    f["env.ps1"] = (
        "# Generated. Dot-source it:  . ./env.ps1   (a variable you already set wins). Development credentials only.\n"
        + "".join(f'if (-not $env:{k}) {{ $env:{k} = "{v}" }}\n' for k, v in exports)
    )

    sh_build, ps_build = [], []
    if "java" in langs:
        sh_build.append(
            'echo "== mvn install (restores the Maven packages)"; mvn -B -q -f "$HERE/../java/pom.xml" install -DskipTests'
        )
        ps_build.append(
            'Write-Host "== mvn install (restores the Maven packages)"; mvn -B -q -f "$Here/../java/pom.xml" install -DskipTests; if ($LASTEXITCODE) { exit $LASTEXITCODE }'
        )
    if "csharp" in langs:
        sln = next((p.name for p in (out / "csharp").glob("*.slnx")), None) or next(
            (p.name for p in (out / "csharp").glob("*.sln")), None
        )
        sh_build.append(
            f'echo "== dotnet build (restores the NuGet packages)"; dotnet build "$HERE/../csharp/{sln}" -nologo -v q'
        )
        ps_build.append(
            f'Write-Host "== dotnet build (restores the NuGet packages)"; dotnet build "$Here/../csharp/{sln}" -nologo -v q; if ($LASTEXITCODE) {{ exit $LASTEXITCODE }}'
        )
    f["build.sh"] = (
        '#!/bin/sh\n# Generated. Restores the packages and builds every generated language.\nset -eu\nHERE=$(cd "$(dirname "$0")" && pwd)\n'
        + "\n".join(sh_build)
        + "\n"
    )
    f["build.ps1"] = (
        "# Generated. Restores the packages and builds every generated language.\n$ErrorActionPreference = 'Stop'\n$Here = $PSScriptRoot\n"
        + "\n".join(ps_build)
        + "\n"
    )

    def command(sid: str, lang: str, shell: str) -> str:
        worker = sid in workers
        root = "$HERE" if shell == "sh" else "."  # the PowerShell child starts in run/
        if lang == "java":
            return (
                f'mvn -B -q -f "{root}/../java/pom.xml" -pl services/{sid} exec:java'
                + (
                    ' -Dexec.args="worker --temporal $FOUNDGINE_TEMPORAL"'
                    if worker and shell == "sh"
                    else ' "-Dexec.args=worker --temporal $env:FOUNDGINE_TEMPORAL"'
                    if worker
                    else ""
                )
            )
        temporal = "$FOUNDGINE_TEMPORAL" if shell == "sh" else "$env:FOUNDGINE_TEMPORAL"
        return f'dotnet run --no-build --project "{root}/../csharp/services/{sid}"' + (
            f" -- worker --temporal {temporal}" if worker else ""
        )

    def mutations_command(sid: str, lang: str, shell: str) -> str:
        """The federated-mutation endpoint and its Temporal worker, hosted by the stitching service (see docs/FEDERATION.md)."""
        root = "$HERE" if shell == "sh" else "."
        temporal = "$FOUNDGINE_TEMPORAL" if shell == "sh" else "$env:FOUNDGINE_TEMPORAL"
        if lang == "java":
            args = f"mutations --port {mutations_port} --temporal {temporal}"
            return (
                f'mvn -B -q -f "{root}/../java/pom.xml" -pl services/{sid} exec:java '
                + (
                    f'-Dexec.args="{args}"'
                    if shell == "sh"
                    else f'"-Dexec.args={args}"'
                )
            )
        return f'dotnet run --no-build --project "{root}/../csharp/services/{sid}" -- mutations --port {mutations_port} --temporal {temporal}'

    lang_of = {
        sid: next((l for l in langs if (out / l / "services" / sid).is_dir()), None)
        for sid in [*owners, *workers]
    }
    topic_lines = "".join(
        f"  create {t['name']} {t['partitions']} {t['replicationFactor']}"
        + "".join(f" {k}={v}" for k, v in sorted(t.get("config", {}).items()))
        + "\n"
        for t in topics["topics"]
    )
    # owner write APIs first (the worker snapshots them over HTTP), the stitching worker once their ports are open
    owners_sh = "".join(
        f"start {i} {command(i, lang_of[i], 'sh')}\n" for i in owners if lang_of[i]
    )
    workers_sh = "".join(
        f"start {i} {command(i, lang_of[i], 'sh')}\n" for i in workers if lang_of[i]
    )
    owners_ps = "".join(
        f"Start-Svc {i} {{ {command(i, lang_of[i], 'ps')} }}\n"
        for i in owners
        if lang_of[i]
    )
    workers_ps = "".join(
        f"Start-Svc {i} {{ {command(i, lang_of[i], 'ps')} }}\n"
        for i in workers
        if lang_of[i]
    )
    mutations_sh = "".join(
        f"start {i}-mutations {mutations_command(i, lang_of[i], 'sh')}\n"
        for i in mutation_hosts
        if lang_of[i]
    )
    mutations_ps = "".join(
        f"Start-Svc {i}-mutations {{ {mutations_command(i, lang_of[i], 'ps')} }}\n"
        for i in mutation_hosts
        if lang_of[i]
    )
    mutations_wait_sh = f"wait_port {mutations_port}\n" if mutations_sh else ""
    mutations_wait_ps = f"Wait-Port {mutations_port}\n" if mutations_ps else ""
    mutations_note = (
        f"; mutations http://localhost:{mutations_port}/api/mutations"
        if mutations_sh
        else ""
    )
    wait_ps = "".join(f"Wait-Port {p}\n" for i, p in owners.items() if lang_of[i])
    wait_sh = "".join(f"wait_port {p}\n" for i, p in owners.items() if lang_of[i])
    f["up.sh"] = f"""#!/usr/bin/env bash
# Generated. Starts {name} locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
#   bash up.sh [--no-build]     logs: run/logs/<service>.log     stop: bash down.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
. ./env.sh
docker compose up -d --wait
echo "== Kafka topics"
create() {{ name=$1; parts=$2; rf=$3; shift 3; cfg=""; for c in "$@"; do cfg="$cfg --config $c"; done
  docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists \\
    --topic "$name" --partitions "$parts" --replication-factor "$rf" $cfg >/dev/null; }}
{topic_lines.rstrip()}
[ "${{1:-}}" = "--no-build" ] || bash ./build.sh
mkdir -p logs pids
start() {{ id=$1; shift; echo "== starting $id"; "$@" >"logs/$id.log" 2>&1 & echo $! >"pids/$id.pid"; }}
wait_port() {{ i=0; until (exec 3<>/dev/tcp/127.0.0.1/$1) 2>/dev/null; do i=$((i+1)); [ $i -gt 60 ] && {{ echo "port $1 did not open; see logs/" >&2; exit 1; }}; sleep 1; done; }}
{owners_sh.rstrip()}
{wait_sh.rstrip()}
{workers_sh.rstrip()}
{mutations_sh.rstrip()}
{mutations_wait_sh.rstrip()}
echo "up: owner APIs {", ".join(f"{i}:{p}" for i, p in owners.items())}{mutations_note}; Temporal UI http://localhost:{ui}"
"""
    f["up.ps1"] = (
        f"""# Generated. Starts {name} locally: infrastructure, topics, build, owner write APIs, then the stitching worker (and its mutation endpoint when mutations are declared).
#   ./up.ps1 [-NoBuild]     logs: run/logs/<service>.log     stop: ./down.ps1
param([switch]$NoBuild)
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
Set-Location $Here
. ./env.ps1
docker compose up -d --wait; if ($LASTEXITCODE) {{ exit $LASTEXITCODE }}
Write-Host '== Kafka topics'
function New-Topic($name, $parts, $rf, [string[]]$cfg) {{
  $args = @('compose','exec','-T','kafka','/opt/kafka/bin/kafka-topics.sh','--bootstrap-server','localhost:9092','--create','--if-not-exists','--topic',$name,'--partitions',$parts,'--replication-factor',$rf)
  foreach ($c in $cfg) {{ $args += @('--config', $c) }}
  docker @args | Out-Null
}}
"""
        + "".join(
            f'New-Topic "{t["name"]}" {t["partitions"]} {t["replicationFactor"]} @('
            + ",".join(f'"{k}={v}"' for k, v in sorted(t.get("config", {}).items()))
            + ")\n"
            for t in topics["topics"]
        )
        + f"""if (-not $NoBuild) {{ & ./build.ps1 }}
New-Item -ItemType Directory -Force logs, pids | Out-Null
function Start-Svc($id, [scriptblock]$cmd) {{
  Write-Host "== starting $id"
  $p = Start-Process pwsh -ArgumentList '-NoProfile','-Command',$cmd.ToString() -RedirectStandardOutput "logs/$id.log" -RedirectStandardError "logs/$id.err.log" -PassThru -WindowStyle Hidden
  $p.Id | Set-Content "pids/$id.pid"
}}
function Wait-Port($port) {{ foreach ($i in 1..60) {{ if (Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue) {{ return }}; Start-Sleep 1 }}; throw "port $port did not open; see logs/" }}
{owners_ps.rstrip()}
{wait_ps.rstrip()}
{workers_ps.rstrip()}
{mutations_ps.rstrip()}
{mutations_wait_ps.rstrip()}
Write-Host "up: owner APIs {", ".join(f"{i}:{p}" for i, p in owners.items())}{mutations_note}; Temporal UI http://localhost:{ui}"
"""
    )
    f["down.sh"] = """#!/bin/sh
# Generated. Stops the services started by up.sh and the infrastructure. --volumes also deletes the databases and topics.
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
for f in pids/*.pid; do [ -f "$f" ] || continue; kill "$(cat "$f")" 2>/dev/null || true; rm -f "$f"; done
if [ "${1:-}" = "--volumes" ]; then docker compose down -v; else docker compose down; fi
"""
    f[
        "down.ps1"
    ] = """# Generated. Stops the services started by up.ps1 and the infrastructure. -Volumes also deletes the databases and topics.
param([switch]$Volumes)
Set-Location $PSScriptRoot
Get-ChildItem pids/*.pid -ErrorAction SilentlyContinue | ForEach-Object { Stop-Process -Id ([int](Get-Content $_)) -Force -ErrorAction SilentlyContinue; Remove-Item $_ }
if ($Volumes) { docker compose down -v } else { docker compose down }
"""
    f[".gitignore"] = "logs/\npids/\n"
    f["README.md"] = (
        f"""# Run {name} locally

Generated by `python codegen/generate.py`. Do not edit. Development only (local credentials, static dev tokens).

Needs Docker{", JDK 21 + Maven (build.sh runs `mvn install`, which puts the generated modules into ~/.m2 so each service can start with `exec:java`)" if "java" in langs else ""}{", .NET 10 SDK" if "csharp" in langs else ""}.

```sh
bash up.sh      # PowerShell: ./up.ps1   - infrastructure, topics, build (restores the packages), owner APIs, stitching worker
bash down.sh    # PowerShell: ./down.ps1 - add --volumes (-Volumes) to also delete the data
bash build.sh    # only restore the packages and build
. ./env.sh      # export the variables the services read, to start one service by hand
```

| What | Where |
|---|---|
| PostgreSQL | `127.0.0.1:{pg}` (user/password `{PG_USER}`), databases: {", ".join(f"`{db_name(sv["database"]["asset"])}`" for sv in services)} |
| Kafka (from the host) | `127.0.0.1:{kafka}` |
| Temporal / UI | `localhost:{temporal}` / http://localhost:{ui} |
"""
        + "".join(
            f"| `{i}` owner write API | http://localhost:{p} |\n"
            for i, p in owners.items()
        )
        + "".join(
            f"| `{i}` stitching worker | Temporal task queue (no HTTP port) |\n"
            for i in workers
        )
        + "".join(
            f"| `{i}` federated mutations | `POST http://localhost:{mutations_port}/api/mutations` (needs `FOUNDGINE_OPERATOR_TOKEN`, set by `env.sh`) |\n"
            for i in mutation_hosts
            if lang_of[i]
        )
        + """
Each service applies its own migrations (`../sync/db/<service>/`) when it starts. Per-service logs: `logs/<service>.log`.
Host ports derive from the set's lowest domain port, so two sets can run side by side.
"""
    )
    return f


def main() -> int:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument(
        "--definitions",
        type=pathlib.Path,
        default=definition_sets.default_definitions(),
    )
    ap.add_argument("--out", type=pathlib.Path, help="default: codegen/output/<set>")
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    defs = a.definitions.resolve()
    out = (
        a.out
        or definition_sets.ROOT / "codegen" / "output" / definition_sets.name_of(defs)
    ).resolve()
    files = build_files(defs, out)
    run = out / "run"
    stale = write_outputs(
        {run / k: line_endings(k, v) for k, v in files.items()},
        check=a.check,
        root=run,
        prune=True,
    )
    if not a.check:
        for p in run.glob("*.sh"):
            p.chmod(0o755)
    if stale:
        print(
            "Generated run folder is stale: " + ", ".join(stale[:10]), file=sys.stderr
        )
        return 1
    print(f"run folder {'is current' if a.check else 'generated'}: {len(files)} files.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
