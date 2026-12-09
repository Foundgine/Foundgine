"""Owner-side persistence: the entity change and its outbox event commit in one database transaction."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

from psycopg import sql
from psycopg.types.json import Jsonb

from .plan import SyncPlan, aggregate_id, envelope, to_db, to_json


def _q(schema: str, table: str) -> sql.Composed:
    return sql.SQL("{}.{}").format(sql.Identifier(schema), sql.Identifier(table))


def write_outbox(conn, service: dict, event: dict) -> None:
    """Appends one envelope to the service's outbox in the caller's transaction."""
    conn.execute(
        sql.SQL("INSERT INTO {} (id, aggregate_type, aggregate_id, event_type, topic, payload) VALUES (%s, %s, %s, %s, %s, %s)")
        .format(_q(service["schema"], service["outbox"]["table"])),
        (event["id"], f"{event['model']['name']}@{event['model']['version']}", event["aggregate"]["id"],
         event["type"], service["events"]["topic"], Jsonb(event)))


class OwnerStore:
    """Writes the models a service owns. Never writes another service's tables (they live in another database)."""

    def __init__(self, plan: SyncPlan, service_id: str, conn, instance: str):
        self.plan, self.service, self.conn, self.instance = plan, plan.service(service_id), conn, instance

    def _row(self, table: dict, data: dict) -> dict:
        missing = [k for k in table["key"] if data.get(k) in (None, "")]
        if missing:
            raise ValueError(f"{table['model']}: key {missing} is required")
        unknown = sorted(set(data) - {c["property"] for c in table["columns"]})
        if unknown:
            raise ValueError(f"{table['model']}: unknown properties {unknown}")
        return {c["property"]: to_db(c, data.get(c["property"])) for c in table["columns"]}

    def _json(self, table: dict, row: dict) -> dict:
        return {c["property"]: to_json(c, row.get(c["property"])) for c in table["columns"]}

    def _select(self, table: dict, key_values: list, lock: bool):
        columns = sql.SQL(", ").join(sql.Identifier(c["column"]) for c in table["columns"])
        where = sql.SQL(" AND ").join(sql.SQL("{} = %s").format(sql.Identifier(k)) for k in table["keyColumns"])
        query = sql.SQL("SELECT {}, row_version FROM {} WHERE {}").format(columns, _q(table["schema"], table["table"]), where)
        if lock:
            query += sql.SQL(" FOR UPDATE")
        return self.conn.execute(query, key_values).fetchone()

    def upsert(self, model: str, data: dict, correlation_id: str | None = None) -> dict | None:
        """Insert or update one row and append its `upserted` event; returns the event (None when nothing changed)."""
        model = self.plan.model_id(self.service, model)
        table = self.plan.table(model)
        row = self._row(table, data)
        key_values = [row[k] for k in table["key"]]
        with self.conn.transaction():
            current = self._select(table, key_values, lock=True)
            target = _q(table["schema"], table["table"])
            if current is None:
                cols = [c["column"] for c in table["columns"]]
                self.conn.execute(sql.SQL("INSERT INTO {} ({}) VALUES ({})").format(
                    target, sql.SQL(", ").join(map(sql.Identifier, cols)), sql.SQL(", ").join(sql.Placeholder() * len(cols))),
                    [row[c["property"]] for c in table["columns"]])
                version = 1
            else:
                existing = {c["property"]: current[i] for i, c in enumerate(table["columns"])}
                if self._json(table, existing) == self._json(table, row):
                    return None
                assignments = sql.SQL(", ").join(sql.SQL("{} = %s").format(sql.Identifier(c["column"]))
                                                 for c in table["columns"] if c["property"] not in table["key"])
                where = sql.SQL(" AND ").join(sql.SQL("{} = %s").format(sql.Identifier(k)) for k in table["keyColumns"])
                version = self.conn.execute(sql.SQL(
                    "UPDATE {} SET {}, row_version = row_version + 1, updated_at = now() WHERE {} RETURNING row_version")
                    .format(target, assignments, where),
                    [row[c["property"]] for c in table["columns"] if c["property"] not in table["key"]] + key_values).fetchone()[0]
            event = envelope(model, "upserted", self.service, self.instance, aggregate_id(table, row), version,
                             self._json(table, row), correlation_id)
            write_outbox(self.conn, self.service, event)
        return event

    def delete(self, model: str, key: dict | str, correlation_id: str | None = None) -> dict | None:
        model = self.plan.model_id(self.service, model)
        table = self.plan.table(model)
        if not isinstance(key, dict):
            key = {table["key"][0]: key}
        key_values = [to_db(next(c for c in table["columns"] if c["property"] == k), key[k]) for k in table["key"]]
        with self.conn.transaction():
            current = self._select(table, key_values, lock=True)
            if current is None:
                return None
            existing = {c["property"]: current[i] for i, c in enumerate(table["columns"])}
            where = sql.SQL(" AND ").join(sql.SQL("{} = %s").format(sql.Identifier(k)) for k in table["keyColumns"])
            self.conn.execute(sql.SQL("DELETE FROM {} WHERE {}").format(_q(table["schema"], table["table"]), where), key_values)
            # The delete event carries the last state (join values) and a version above the last write.
            event = envelope(model, "deleted", self.service, self.instance, aggregate_id(table, existing),
                             current[-1] + 1, self._json(table, existing), correlation_id)
            write_outbox(self.conn, self.service, event)
        return event

    def snapshot(self, model: str | None = None, correlation_id: str | None = None) -> int:
        """Initial load / reconciliation: one `snapshot` event per current row, at the row's current version."""
        tables = [self.plan.table(self.plan.model_id(self.service, model))] if model else self.service["tables"]
        count = 0
        with self.conn.transaction():
            for table in tables:
                columns = sql.SQL(", ").join(sql.Identifier(c["column"]) for c in table["columns"])
                order = sql.SQL(", ").join(map(sql.Identifier, table["keyColumns"]))
                for record in self.conn.execute(sql.SQL("SELECT {}, row_version FROM {} ORDER BY {}").format(
                        columns, _q(table["schema"], table["table"]), order)).fetchall():
                    row = {c["property"]: record[i] for i, c in enumerate(table["columns"])}
                    write_outbox(self.conn, self.service, envelope(
                        table["model"], "snapshot", self.service, self.instance, aggregate_id(table, row), record[-1],
                        self._json(table, row), correlation_id))
                    count += 1
        return count


# ---------------------------------------------------------------------------------------------------------- migrations

HISTORY = "foundgine_schema_history"


def migrate(conn, plan: SyncPlan, service_id: str) -> list[str]:
    """Applies the generated migrations of one service once (checksummed); returns the scripts applied now."""
    service = plan.service(service_id)
    directory = plan.path.parent / "db" / service_id
    applied = []
    with conn.transaction():
        conn.execute(f"CREATE TABLE IF NOT EXISTS public.{HISTORY} (script varchar(255) PRIMARY KEY, checksum char(64) NOT NULL, "
                     "plan_fingerprint char(64) NOT NULL, applied_at timestamptz NOT NULL DEFAULT now())")
        conn.execute("SELECT pg_advisory_xact_lock(hashtext(%s))", (HISTORY,))
        for script in sorted(directory.glob("V*.sql"), key=lambda p: int(p.name[1:].split("__")[0])):
            text = script.read_text(encoding="utf-8")
            checksum = hashlib.sha256(text.encode()).hexdigest()
            row = conn.execute(f"SELECT checksum FROM public.{HISTORY} WHERE script = %s", (script.name,)).fetchone()
            if row:
                if row[0] != checksum:
                    raise RuntimeError(f"{service['id']}: applied migration {script.name} was changed (checksum mismatch); "
                                       "add a new V<n> migration instead")
                continue
            conn.execute(text)
            conn.execute(f"INSERT INTO public.{HISTORY} (script, checksum, plan_fingerprint) VALUES (%s, %s, %s)",
                         (script.name, checksum, plan.fingerprint))
            applied.append(script.name)
    return applied


def seed(plan: SyncPlan, service_id: str, conn, instance: str, definitions: Path) -> int:
    """Writes the domain's demo rows (domains/<domain>/data.yaml) through the owner write path, so each produces an event."""
    import yaml
    service = plan.service(service_id)
    data_file = definitions / "domains" / service["domain"] / "data.yaml" if service.get("domain") else None
    if data_file is None or not data_file.is_file():
        return 0
    rows = (yaml.safe_load(data_file.read_text(encoding="utf-8")) or {}).get("data", {})
    store, written = OwnerStore(plan, service_id, conn, instance), 0
    for table in service["tables"]:  # plan order: referenced tables first within a service
        for row in rows.get(table["name"], []):
            if store.upsert(table["model"], row) is not None:
                written += 1
    return written


def dump(conn, schema: str, table: str) -> list[dict]:
    cursor = conn.execute(sql.SQL("SELECT * FROM {}").format(_q(schema, table)))
    names = [d.name for d in cursor.description]
    return [dict(zip(names, r)) for r in cursor.fetchall()]


def load_json(path: Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))
