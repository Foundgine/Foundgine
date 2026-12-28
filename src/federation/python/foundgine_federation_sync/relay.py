"""Outbox poller: relays unpublished outbox rows to the service's events topic (at-least-once).

Rows are locked with SKIP LOCKED, published, flushed and only then marked published in the same transaction, so a crash
between publish and commit republishes (consumers deduplicate through the inbox) and never loses an event. The production
alternative is the generated Debezium outbox connector (codegen/output/<set>/sync/debezium/); never run both against one database.
"""

from __future__ import annotations

import json

from psycopg import sql

from .plan import SyncPlan


class OutboxRelay:
    def __init__(self, plan: SyncPlan, service_id: str, conn, transport):
        self.plan, self.service, self.conn, self.transport = (
            plan,
            plan.service(service_id),
            conn,
            transport,
        )
        if not self.service["outbox"]:
            raise ValueError(f"service '{service_id}' publishes no events")
        self.table = sql.SQL("{}.{}").format(
            sql.Identifier(self.service["schema"]),
            sql.Identifier(self.service["outbox"]["table"]),
        )

    def publish_pending(self, limit: int | None = None) -> int:
        limit = limit or self.plan.data["relay"]["batchSize"]
        with self.conn.transaction():
            rows = self.conn.execute(
                sql.SQL(
                    "SELECT id, event_key, topic, payload FROM {} WHERE published_at IS NULL ORDER BY sequence LIMIT %s "
                    "FOR UPDATE SKIP LOCKED"
                ).format(self.table),
                (limit,),
            ).fetchall()
            if not rows:
                return 0
            for _, key, topic, payload in rows:
                self.transport.publish(
                    topic,
                    key,
                    json.dumps(payload, sort_keys=True, separators=(",", ":")).encode(),
                )
            self.transport.flush()  # raises on any failed delivery -> rollback -> rows stay unpublished
            self.conn.execute(
                sql.SQL("UPDATE {} SET published_at = now() WHERE id = ANY(%s)").format(
                    self.table
                ),
                ([r[0] for r in rows],),
            )
        return len(rows)

    def drain(self) -> int:
        total = 0
        while (count := self.publish_pending()) > 0:
            total += count
        return total
