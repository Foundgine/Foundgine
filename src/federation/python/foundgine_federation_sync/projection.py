"""Composite projection consumer (customer-health-api): Kafka events + inbox -> locally persisted CustomerHealth rows.

Per message, in ONE database transaction: inbox insert (idempotency) -> origin/ownership checks -> versioned source-state
upsert -> recomputation of the affected composites -> the composite's own outbox event. The Kafka offset is committed only
after that transaction commits, so a crash replays the message and the inbox turns the replay into a no-op.

Rules (services.yaml composition, sync.yaml projections, all compiled into generated/sync-plan.v1.json):
  * a source event is accepted only from the service that owns its model and only on that service's events topic
    (forged origins are recorded as `rejected`); events this service published itself are recorded as `own-origin`;
  * per aggregate, an event whose version is not above the stored version is `stale` (snapshot at the same version: `unchanged`);
  * the first insert of a composite waits for every required part (customer_health_pending); an existing row is updated
    immediately; after `completeness.timeout` a waiting composite is written with sync_status `incomplete`;
  * with deletionPropagation, deleting a required part deletes the composite;
  * aggregates (OpenTickets) are counted over the subscribed source rows that match their `where`;
  * a malformed message goes straight to the dead-letter topic; a message that keeps failing goes there after maxAttempts.
"""
from __future__ import annotations

import datetime as dt
import json
import logging
import uuid

from psycopg import sql
from psycopg.types.json import Jsonb

from .plan import SyncPlan, envelope, event_kind
from .store import write_outbox

log = logging.getLogger(__name__)

REQUIRED_FIELDS = ("id", "type", "schemaVersion", "model", "origin", "aggregate", "timestamp", "data")


class InvalidEvent(Exception):
    """A message that can never be processed (poison): dead-lettered without retries."""


def parse_event(value: bytes) -> dict:
    try:
        event = json.loads(value)
    except (ValueError, UnicodeDecodeError) as error:
        raise InvalidEvent(f"not JSON: {error}") from None
    if not isinstance(event, dict):
        raise InvalidEvent("envelope is not an object")
    missing = [f for f in REQUIRED_FIELDS if f not in event]
    if missing:
        raise InvalidEvent(f"envelope fields missing: {missing}")
    if event["schemaVersion"] != 1:
        raise InvalidEvent(f"unsupported envelope schemaVersion {event['schemaVersion']!r}")
    try:
        uuid.UUID(str(event["id"]))
        model, origin, aggregate = event["model"], event["origin"], event["aggregate"]
        model_id = f"{model['name']}@{model['version']}"
        origin_service, origin_instance = str(origin["serviceId"]), str(origin["instanceId"])
        aggregate_id, version = str(aggregate["id"]), int(aggregate["version"])
    except (KeyError, TypeError, ValueError) as error:
        raise InvalidEvent(f"malformed envelope: {error!r}") from None
    if event_kind(event) not in ("upserted", "deleted", "snapshot"):
        raise InvalidEvent(f"unknown event type {event['type']!r}")
    if not isinstance(event["data"], dict):
        raise InvalidEvent("data is not an object")
    event["_model"], event["_origin"] = model_id, (origin_service, origin_instance)
    event["_aggregate"], event["_version"] = aggregate_id, version
    return event


class ProjectionConsumer:
    def __init__(self, plan: SyncPlan, service_id: str, conn, transport, instance: str):
        self.plan, self.service, self.conn, self.transport, self.instance = plan, plan.service(service_id), conn, transport, instance
        self.composition = self.service.get("composition")
        if not self.composition or not self.service.get("inbox"):
            raise ValueError(f"service '{service_id}' declares no composition with an inbox")
        schema = self.service["schema"]
        self.target = plan.table(self.composition["model"])
        self.q = {name: sql.SQL("{}.{}").format(sql.Identifier(schema), sql.Identifier(table)) for name, table in {
            "inbox": self.service["inbox"]["table"], "sources": self.composition["sourcesTable"],
            "pending": self.composition["pendingTable"], "target": self.target["table"]}.items()}
        self.subscriptions = {s["model"]: s for s in self.service["subscriptions"]}
        self.topics = sorted({s["topic"] for s in self.service["subscriptions"]})
        self.group = self.service["subscriptions"][0]["consumerGroup"]
        self.topic_owner = {s["topic"]: s["from"] for s in self.service["subscriptions"]}
        self.join_property = {p["model"]: p["joinProperty"] for p in self.composition["parts"]}
        self.join_property.update({a["count"]: a["joinProperty"] for a in self.composition["aggregates"]})
        self.max_attempts = plan.data["consumers"]["maxAttempts"]
        self.columns = {c["property"]: c for c in self.target["columns"]}
        self.key = self.composition["key"]
        self.timeout = dt.timedelta(milliseconds=self.composition["completeness"]["timeoutMs"])
        self.stats: dict[str, int] = {}

    # ------------------------------------------------------------------------------------------------------ consume

    def run(self, consumer=None, max_messages: int | None = None, idle_polls: int = 1, poll_timeout: float = 0.0) -> int:
        """Processes messages until `idle_polls` consecutive empty polls (or max_messages); returns the messages handled."""
        own = consumer is None
        consumer = consumer or self.transport.consumer(self.group, self.topics)
        handled, idle = 0, 0
        try:
            while max_messages is None or handled < max_messages:
                message = consumer.poll(poll_timeout)
                if message is None:
                    idle += 1
                    if idle >= idle_polls:
                        break
                    continue
                idle = 0
                self.handle(message)
                consumer.commit(message)  # only after the database transaction committed
                handled += 1
        finally:
            if own:
                consumer.close()
        return handled

    def handle(self, message) -> str:
        try:
            event = parse_event(message.value)
        except InvalidEvent as error:
            return self._dead_letter(message, str(error), None)
        last_error = None
        for attempt in range(1, self.max_attempts + 1):
            try:
                outcome = self._apply(message, event)
                self.stats[outcome] = self.stats.get(outcome, 0) + 1
                return outcome
            except Exception as error:  # noqa: BLE001 - transient or persistent; retried, then dead-lettered
                last_error = error
                log.warning("event %s attempt %d/%d failed: %s", event["id"], attempt, self.max_attempts, error)
        return self._dead_letter(message, repr(last_error), event)

    def _dead_letter(self, message, reason: str, event: dict | None) -> str:
        headers = {"reason": reason, "topic": message.topic, "partition": message.partition, "offset": message.offset}
        body = {"deadLetter": headers, "value": message.value.decode("utf-8", "replace")}
        self.transport.publish(self.plan.dead_letter_topic(message.topic), message.key,
                               json.dumps(body, sort_keys=True).encode())
        self.transport.flush()
        if event is not None:
            with self.conn.transaction():
                self._inbox(event, message, "dead-lettered")
        self.stats["dead-lettered"] = self.stats.get("dead-lettered", 0) + 1
        return "dead-lettered"

    def _inbox(self, event: dict, message, outcome: str) -> bool:
        return self.conn.execute(sql.SQL(
            "INSERT INTO {} (event_id, model, aggregate_id, aggregate_version, origin_service, origin_instance, topic, "
            "kafka_partition, kafka_offset, outcome) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s) "
            "ON CONFLICT (event_id) DO NOTHING").format(self.q["inbox"]),
            (event["id"], event["_model"], event["_aggregate"], event["_version"], event["_origin"][0], event["_origin"][1],
             message.topic, message.partition, message.offset, outcome)).rowcount == 1

    def _apply(self, message, event: dict) -> str:
        model, (origin_service, _) = event["_model"], event["_origin"]
        with self.conn.transaction():
            if origin_service == self.service["id"]:
                outcome = "own-origin"
            elif self.topic_owner.get(message.topic) != origin_service or (
                    model in self.subscriptions and self.subscriptions[model]["from"] != origin_service):
                outcome = "rejected"  # forged origin: not the topic's owner or not the model's owner
            elif model not in self.subscriptions:
                outcome = "ignored"   # published by the owner, but not subscribed (e.g. Invoice@v1)
            else:
                outcome = None
            if not self._inbox(event, message, outcome or "applied"):
                return "duplicate"
            if outcome:
                if outcome == "rejected":
                    log.warning("rejected event %s: model %s from %s on %s", event["id"], model, origin_service, message.topic)
                return outcome
            outcome = self._apply_source(event)
            if outcome != "applied":
                self.conn.execute(sql.SQL("UPDATE {} SET outcome = %s WHERE event_id = %s").format(self.q["inbox"]),
                                  (outcome, event["id"]))
            return outcome

    # ------------------------------------------------------------------------------------------------- source state

    def _apply_source(self, event: dict) -> str:
        model, aggregate, version, kind = event["_model"], event["_aggregate"], event["_version"], event_kind(event)
        current = self.conn.execute(sql.SQL(
            "SELECT aggregate_version, join_value FROM {} WHERE model = %s AND aggregate_id = %s FOR UPDATE")
            .format(self.q["sources"]), (model, aggregate)).fetchone()
        if current and version <= current[0]:
            return "unchanged" if kind == "snapshot" and version == current[0] else "stale"
        join = event["data"].get(self.join_property[model])
        join = None if join is None else str(join)
        self.conn.execute(sql.SQL(
            "INSERT INTO {} (model, aggregate_id, aggregate_version, join_value, data, deleted) VALUES (%s, %s, %s, %s, %s, %s) "
            "ON CONFLICT (model, aggregate_id) DO UPDATE SET aggregate_version = EXCLUDED.aggregate_version, "
            "join_value = EXCLUDED.join_value, data = EXCLUDED.data, deleted = EXCLUDED.deleted, updated_at = now()")
            .format(self.q["sources"]), (model, aggregate, version, join, Jsonb(event["data"]), kind == "deleted"))
        for value in {join, current[1] if current else None} - {None}:
            self.recompute(value, event)
        return "applied"

    # ---------------------------------------------------------------------------------------------------- composite

    def _sources(self, model: str, join: str, include_deleted: bool = False) -> list[tuple[dict, bool]]:
        query = "SELECT data, deleted FROM {} WHERE model = %s AND join_value = %s" + ("" if include_deleted else " AND NOT deleted")
        return self.conn.execute(sql.SQL(query + " ORDER BY aggregate_id").format(self.q["sources"]), (model, join)).fetchall()

    def _values(self, join: str) -> tuple[dict, list[str], bool]:
        parts, missing, any_part = {}, [], False
        for part in self.composition["parts"]:
            rows = self._sources(part["model"], join)
            parts[part["model"]] = rows[0][0] if rows else None
            any_part = any_part or bool(rows)
            if part["required"] and not rows:
                missing.append(part["model"])
        values = {self.key: join}
        for copy in self.composition["copies"]:
            source = parts.get(copy["from"])
            values[copy["property"]] = source.get(copy["property"]) if source else None
        for aggregate in self.composition["aggregates"]:
            where = aggregate.get("where")
            rows = self._sources(aggregate["count"], join)
            values[aggregate["property"]] = sum(
                1 for data, _ in rows if not where or data.get(where["property"]) in where["in"])
        return values, missing, any_part

    def _current(self, join: str):
        props = list(self.columns)
        row = self.conn.execute(sql.SQL("SELECT {}, row_version, sync_status FROM {} WHERE {} = %s FOR UPDATE").format(
            sql.SQL(", ").join(sql.Identifier(self.columns[p]["column"]) for p in props), self.q["target"],
            sql.Identifier(self.columns[self.key]["column"])), (join,)).fetchone()
        return None if row is None else ({p: row[i] for i, p in enumerate(props)}, row[-2], row[-1])

    def recompute(self, join: str, cause: dict | None = None, now: dt.datetime | None = None, force_incomplete: bool = False) -> str:
        values, missing, any_part = self._values(join)
        current = self._current(join)
        key_col = sql.Identifier(self.columns[self.key]["column"])
        if missing and not force_incomplete:
            tombstoned = [m for m in missing if self._sources(m, join, include_deleted=True)]
            if current is None:
                if (any_part or values.get("OpenTickets")) and not (self.composition["deletionPropagation"] and tombstoned):
                    self.conn.execute(sql.SQL("INSERT INTO {} (join_value) VALUES (%s) ON CONFLICT DO NOTHING")
                                      .format(self.q["pending"]), (join,))
                    return "pending"
                self.conn.execute(sql.SQL("DELETE FROM {} WHERE join_value = %s").format(self.q["pending"]), (join,))
                return "absent"
            if self.composition["deletionPropagation"] and tombstoned:
                self.conn.execute(sql.SQL("DELETE FROM {} WHERE {} = %s").format(self.q["target"], key_col), (join,))
                self._emit("deleted", current[0], current[1] + 1, cause)
                return "deleted"
        status = "incomplete" if missing else "complete"
        props = list(self.columns)
        if current is None:
            self.conn.execute(sql.SQL("INSERT INTO {} ({}, sync_status) VALUES ({}, %s)").format(
                self.q["target"], sql.SQL(", ").join(sql.Identifier(self.columns[p]["column"]) for p in props),
                sql.SQL(", ").join(sql.Placeholder() * len(props))), [values[p] for p in props] + [status])
            version = 1
        else:
            if current[0] == values and current[2] == status:
                self.conn.execute(sql.SQL("DELETE FROM {} WHERE join_value = %s").format(self.q["pending"]), (join,))
                return "unchanged"
            others = [p for p in props if p != self.key]
            version = self.conn.execute(sql.SQL(
                "UPDATE {} SET {}, sync_status = %s, row_version = row_version + 1, updated_at = now() WHERE {} = %s "
                "RETURNING row_version").format(self.q["target"], sql.SQL(", ").join(
                    sql.SQL("{} = %s").format(sql.Identifier(self.columns[p]["column"])) for p in others), key_col),
                [values[p] for p in others] + [status, join]).fetchone()[0]
        if status == "complete":
            self.conn.execute(sql.SQL("DELETE FROM {} WHERE join_value = %s").format(self.q["pending"]), (join,))
        self._emit("upserted", values, version, cause)
        return status

    def _emit(self, kind: str, values: dict, version: int, cause: dict | None) -> None:
        data = dict(values)
        write_outbox(self.conn, self.service, envelope(
            self.composition["model"], kind, self.service, self.instance, str(values[self.key]), version, data,
            cause.get("correlationId") if cause else None, cause.get("id") if cause else None))

    # ---------------------------------------------------------------------------------------------- maintenance

    def check_completeness(self, now: dt.datetime | None = None) -> list[str]:
        """Writes composites that waited longer than completeness.timeout as `incomplete` (onTimeout: mark-incomplete)."""
        if self.composition["completeness"]["onTimeout"] != "mark-incomplete":
            return []
        written = []
        with self.conn.transaction():
            now = now or self.conn.execute("SELECT now()").fetchone()[0]
            for (join,) in self.conn.execute(sql.SQL(
                    "SELECT join_value FROM {} WHERE first_seen_at <= %s ORDER BY join_value FOR UPDATE SKIP LOCKED")
                    .format(self.q["pending"]), (now - self.timeout,)).fetchall():
                if self.recompute(join, force_incomplete=True) in ("incomplete", "complete"):
                    written.append(join)
                self.conn.execute(sql.SQL("DELETE FROM {} WHERE join_value = %s").format(self.q["pending"]), (join,))
        return written

    def rebuild(self) -> int:
        """Recomputes every composite from the stored source state (after a code fix or a lost projection table)."""
        with self.conn.transaction():
            joins = [r[0] for r in self.conn.execute(sql.SQL(
                "SELECT DISTINCT join_value FROM {} WHERE join_value IS NOT NULL UNION "
                "SELECT {} FROM {} ORDER BY 1").format(
                self.q["sources"], sql.Identifier(self.columns[self.key]["column"]), self.q["target"])).fetchall()]
            for join in joins:
                self.recompute(join)
        return len(joins)

    def reset(self) -> None:
        """Clears the projection, its source state, pending and inbox (a full replay from the topics follows)."""
        with self.conn.transaction():
            for name in ("target", "sources", "pending", "inbox"):
                self.conn.execute(sql.SQL("DELETE FROM {}").format(self.q[name]))
