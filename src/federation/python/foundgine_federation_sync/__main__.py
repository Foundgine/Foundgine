"""Command line of the federation sync runtime.

  python -m foundgine_federation_sync [--memory] <command>
    migrate [--service S]       apply codegen/output/<set>/sync/db/<service>/V*.sql (checksummed, once)
    topics                      create the topics of codegen/output/<set>/sync/kafka/topics.v1.json
    seed [--service S] [--tenant T]   write domains/<d>/data.yaml (tenant dev-tenant) and data.<tenant>.yaml through the owner
                                write path (entity + outbox); --tenant limits it to the named tenants
    snapshot [--service S] [--tenant T] [--model M]   one `snapshot` event per current row (initial load / reconciliation)
                                of every tenant, or of the tenants named
    snapshot --service S --tenant T --model M --where Property=Value   only one subject's rows
    query --tenant T --key K [--workflow W [--verified]]   one composite, checked against its owners
    repair [--loop]             ask owners again for rows the composite lacks (needs the owners' databases)
    relay [--service S] [--loop]           outbox poller -> Kafka (sync.yaml relay)
    consume [--service S] [--loop]         projection consumer (inbox + CustomerHealth)
    check-completeness          write composites that waited past completeness.timeout as `incomplete`
    reset --yes                 clear the projection and its source state (then snapshot, relay, consume)
    rebuild [--replay]          recompute composites from source state (--replay: clear and re-consume the topics)
    show                        print the composite rows (all tenants, tenant_id first) as JSON lines
    demo                        migrate, topics, seed, relay, consume, show (one process; --memory: no Kafka)
Connection strings come from FOUNDGINE_SECRET_<ASSET> (sync-plan.v1.json `database.environment`), Kafka from
FOUNDGINE_SECRET_KAFKA_BOOTSTRAP. --memory replaces Kafka with the in-process transport (only useful within one process).
"""

from __future__ import annotations

import argparse
import json
import logging
import sys
import time

from .plan import DEFAULT_DEFINITIONS, DEFAULT_PLAN, PlanError, SyncPlan
from .runtime import Federation, to_line


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="foundgine_federation_sync", description=__doc__.splitlines()[0]
    )
    parser.add_argument("--plan", default=str(DEFAULT_PLAN))
    parser.add_argument("--definitions", default=str(DEFAULT_DEFINITIONS))
    parser.add_argument(
        "--memory", action="store_true", help="in-process transport instead of Kafka"
    )
    parser.add_argument("-v", "--verbose", action="store_true")
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("migrate", "seed", "relay", "consume", "snapshot"):
        sub = commands.add_parser(name)
        sub.add_argument("--service", action="append")
        if name in ("relay", "consume"):
            sub.add_argument(
                "--loop", action="store_true", help="run until interrupted"
            )
        if name in ("seed", "snapshot"):
            sub.add_argument(
                "--tenant", action="append", help="limit to this tenant (repeatable)"
            )
        if name == "snapshot":
            sub.add_argument("--model")
            sub.add_argument(
                "--where", help="Property=Value; needs --model and --tenant"
            )
    query = commands.add_parser("query")
    query.add_argument("--tenant", required=True)
    query.add_argument("--key", required=True)
    query.add_argument(
        "--workflow",
        help="use the consistency this workflow declares (default: verify all)",
    )
    query.add_argument(
        "--verified", action="store_true", help="with --workflow: verify every domain"
    )
    commands.add_parser("repair").add_argument(
        "--loop", action="store_true", help="run until interrupted"
    )
    commands.add_parser("topics")
    commands.add_parser("check-completeness")
    commands.add_parser("rebuild").add_argument("--replay", action="store_true")
    commands.add_parser(
        "reset", help="clear the projection; follow with snapshot, relay and consume"
    ).add_argument(
        "--yes",
        action="store_true",
        required=True,
        help="confirm: every stored composite is deleted until the snapshots arrive",
    )
    commands.add_parser("show")
    commands.add_parser("demo")
    args = parser.parse_args(argv)
    logging.basicConfig(
        level=logging.INFO if args.verbose else logging.WARNING,
        format="%(levelname)s %(name)s: %(message)s",
    )

    try:
        plan = SyncPlan.load(args.plan)
        federation = (
            Federation.memory(plan, definitions=args.definitions)
            if args.memory
            else Federation(plan, definitions=args.definitions)
        )
    except PlanError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    try:
        return run(federation, args)
    except PlanError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    finally:
        federation.close()


def report(label: str, value) -> None:
    print(f"{label}: {json.dumps(value, default=str, sort_keys=True)}")


def run(federation: Federation, args) -> int:
    interval = federation.plan.data["relay"]["intervalMs"] / 1000
    command = args.command
    if command == "migrate":
        report("migrated", federation.migrate(args.service))
    elif command == "topics":
        report("topics", federation.ensure_topics())
    elif command == "seed":
        report("seeded", federation.seed(args.service, args.tenant))
    elif command == "snapshot":
        from .store import OwnerStore
        from .plan import instance_id

        for service in args.service or federation.publishers:
            store = OwnerStore(
                federation.plan, service, federation.conn(service), instance_id(service)
            )
            where = None
            if args.where:
                name, separator, value = args.where.partition("=")
                if not separator or not args.tenant:
                    raise PlanError(
                        "--where needs Property=Value, --model and --tenant"
                    )
                where = (name, value)
            if args.tenant:
                counts = {
                    t: store.snapshot(args.model, tenant=t, where=where)
                    for t in args.tenant
                }
            else:
                counts = store.snapshot(args.model)
            report(f"snapshot {service}", counts)
    elif command == "relay":
        while True:
            report("relayed", federation.relay(args.service))
            if not args.loop:
                break
            time.sleep(interval)
    elif command == "consume":
        service = (args.service or [None])[0]
        if args.loop:
            projection = federation.consumer(service)
            consumer = federation.transport.consumer(
                projection.group, projection.topics
            )
            try:
                while True:
                    projection.run(consumer, idle_polls=1, poll_timeout=1.0)
                    projection.check_completeness()
            except KeyboardInterrupt:
                pass
            finally:
                consumer.close()
            report("consumed", projection.stats)
        else:
            report(
                "consumed", federation.consume(service, idle_polls=5, poll_timeout=1.0)
            )
    elif command == "query":
        record = (
            federation.read(args.tenant, args.key, args.workflow, args.verified)
            if args.workflow
            else federation.query(args.tenant, args.key)
        )
        print(json.dumps(record, default=str, sort_keys=True))
    elif command == "repair":
        while True:
            report("repaired", federation.repair())
            if not args.loop:
                break
            time.sleep(interval)
    elif command == "check-completeness":
        report("incomplete", federation.consumer().check_completeness())
    elif command == "rebuild":
        projection = federation.consumer()
        if args.replay:
            projection.reset()
            consumer = federation.transport.consumer(
                f"{projection.group}-replay-{int(time.time())}", projection.topics
            )
            try:
                handled = projection.run(consumer, idle_polls=5, poll_timeout=1.0)
            finally:
                consumer.close()
            report("replayed", {"handled": handled, **projection.stats})
        report("rebuilt", projection.rebuild())
    elif command == "reset":
        federation.consumer().reset()
        report("reset", "projection cleared")
    elif command == "show":
        for row in federation.show():
            print(to_line(row))
    elif command == "demo":
        report("migrated", federation.migrate())
        report("topics", federation.ensure_topics())
        report("seeded", federation.seed())
        report("relayed", federation.relay())
        poll = 0.0 if args.memory else 1.0
        report(
            "consumed",
            federation.consume(idle_polls=1 if args.memory else 10, poll_timeout=poll),
        )
        report(
            "relayed", federation.relay(federation.composers)
        )  # the composite's own CustomerHealth events
        for row in federation.show():
            print(to_line(row))
    return 0


if __name__ == "__main__":
    sys.exit(main())
