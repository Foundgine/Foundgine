"""Wires the plan to databases and a transport: one connection per service database, the relay per publishing service and
the projection consumer per composing service. Used by the CLI (__main__) and the tests."""

from __future__ import annotations

import json
from pathlib import Path

import psycopg

from .plan import DEFAULT_DEFINITIONS, SyncPlan, instance_id
from .projection import ProjectionConsumer
from .relay import OutboxRelay
from .store import OwnerStore, dump, load_json, migrate, seed
from .transport import KafkaTransport, MemoryTransport


class Federation:
    def __init__(
        self,
        plan: SyncPlan,
        transport=None,
        definitions: Path = DEFAULT_DEFINITIONS,
        connections: dict | None = None,
    ):
        self.plan, self.definitions = plan, Path(definitions)
        self.transport = (
            transport
            if transport is not None
            else KafkaTransport(plan.bootstrap_servers())
        )
        self._connections = dict(connections or {})

    @classmethod
    def memory(cls, plan: SyncPlan | None = None, **kwargs) -> "Federation":
        plan = plan or SyncPlan.load()
        return cls(
            plan, MemoryTransport(plan.data["transport"]["partitions"]), **kwargs
        )

    def conn(self, service_id: str):
        if service_id not in self._connections:
            self._connections[service_id] = psycopg.connect(
                self.plan.connection_info(self.plan.service(service_id)),
                autocommit=True,
            )
        return self._connections[service_id]

    def close(self) -> None:
        for conn in self._connections.values():
            conn.close()
        self._connections.clear()

    @property
    def service_ids(self) -> list[str]:
        return list(self.plan.services)

    @property
    def publishers(self) -> list[str]:
        return [s for s in self.service_ids if self.plan.service(s)["outbox"]]

    @property
    def composers(self) -> list[str]:
        return [s for s in self.service_ids if self.plan.service(s).get("composition")]

    def topics(self) -> list[dict]:
        return load_json(self.plan.path.parent / "kafka" / "topics.v1.json")["topics"]

    # ------------------------------------------------------------------------------------------------------ steps

    def migrate(self, services: list[str] | None = None) -> dict[str, list[str]]:
        return {
            s: migrate(self.conn(s), self.plan, s) for s in services or self.service_ids
        }

    def ensure_topics(self) -> int:
        topics = self.topics()
        self.transport.ensure_topics(topics)
        return len(topics)

    def seed(
        self, services: list[str] | None = None, tenants: list[str] | None = None
    ) -> dict[str, int]:
        return {
            s: seed(
                self.plan, s, self.conn(s), instance_id(s), self.definitions, tenants
            )
            for s in services or self.publishers
        }

    def relay(self, services: list[str] | None = None) -> dict[str, int]:
        return {
            s: OutboxRelay(self.plan, s, self.conn(s), self.transport).drain()
            for s in services or self.publishers
        }

    def consumer(self, service_id: str | None = None) -> ProjectionConsumer:
        service_id = service_id or self.composers[0]
        return ProjectionConsumer(
            self.plan,
            service_id,
            self.conn(service_id),
            self.transport,
            instance_id(service_id),
        )

    def ask_owner(self, request: dict):
        """Default owner call, through the owner's database: `publish` writes the rows to its outbox and returns how
        many; otherwise the rows as they are now are returned. Pass another `ask` to go through the owner's API."""
        service = request["service"]
        store = OwnerStore(self.plan, service, self.conn(service), instance_id(service))
        where = (request["property"], request["key"])
        if request["publish"]:
            return store.snapshot(
                request["model"], tenant=request["tenant"], where=where
            )
        return store.current(request["model"], tenant=request["tenant"], where=where)

    def query(self, tenant: str, key: str, ask=None, now=None) -> dict | None:
        """One composite, reconciled against its owners (ProjectionConsumer.reconcile)."""
        return self.consumer().reconcile(tenant, key, ask or self.ask_owner, now)

    def read(
        self,
        tenant: str,
        key: str,
        workflow: str,
        require_verified=False,
        ask=None,
        now=None,
    ) -> dict | None:
        """One composite at the workflow's declared consistency (ProjectionConsumer.read)."""
        return self.consumer().read(
            tenant, key, workflow, ask or self.ask_owner, require_verified, now
        )

    def repair(self, ask=None, now=None) -> dict:
        """Asks each owner to publish the rows the composite lacks; they arrive as ordinary events."""
        ask = ask or self.ask_owner
        requests = self.consumer().claim_repairs(now)
        republished, failed = 0, []
        for r in requests:
            try:
                republished += ask(r)
            except (
                Exception
            ) as error:  # an owner that is down is asked again after the backoff
                failed.append(
                    f"{r['service']} {r['model']} {r['tenant']}/{r['key']}: {error}"
                )
        return {
            "requested": len(requests),
            "republished": republished,
            "failed": failed,
        }

    def consume(
        self,
        service_id: str | None = None,
        idle_polls: int = 1,
        poll_timeout: float = 0.0,
        consumer=None,
    ) -> dict:
        projection = self.consumer(service_id)
        handled = projection.run(
            consumer, idle_polls=idle_polls, poll_timeout=poll_timeout
        )
        return {"handled": handled, **projection.stats}

    def show(self, service_id: str | None = None) -> list[dict]:
        service = self.plan.service(service_id or self.composers[0])
        table = self.plan.table(service["composition"]["model"])
        rows = dump(self.conn(service["id"]), table["schema"], table["table"])
        return sorted(
            rows,
            key=lambda r: tuple(
                str(r[c]) for c in [self.plan.tenant_column, *table["keyColumns"]]
            ),
        )


def to_line(row: dict) -> str:
    return json.dumps(row, default=str, ensure_ascii=False)
