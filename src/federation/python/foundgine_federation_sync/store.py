"""Owner-side persistence: the entity change and its outbox event commit in one database transaction."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

from psycopg import sql
from psycopg.types.json import Jsonb

from .plan import (
    PlanError,
    SyncPlan,
    aggregate_id,
    check_tenant,
    envelope,
    message_key,
    tenant_data_files,
    to_db,
    to_json,
)


def _q(schema: str, table: str) -> sql.Composed:
    return sql.SQL("{}.{}").format(sql.Identifier(schema), sql.Identifier(table))


def write_outbox(conn, plan: SyncPlan, service: dict, event: dict) -> None:
    """Appends one envelope to the service's outbox in the caller's transaction (the tenant column mirrors the envelope's)."""
    conn.execute(
        sql.SQL(
            "INSERT INTO {} (id, {}, aggregate_type, aggregate_id, event_key, event_type, topic, payload) "
            "VALUES (%s, %s, %s, %s, %s, %s, %s, %s)"
        ).format(
            _q(service["schema"], service["outbox"]["table"]),
            sql.Identifier(plan.tenant_column),
        ),
        (
            event["id"],
            event["tenant"],
            f"{event['model']['name']}@{event['model']['version']}",
            event["aggregate"]["id"],
            message_key(event["tenant"], event["aggregate"]["id"]),
            event["type"],
            service["events"]["topic"],
            Jsonb(event),
        ),
    )


class OwnerStore:
    """Writes the models a service owns. Never writes another service's tables (they live in another database).

    Every write names its tenant: rows are keyed by (tenant, business key), so two tenants can hold the same key, and an
    event carries the tenant it belongs to. There is no default tenant on this path.
    """

    def __init__(self, plan: SyncPlan, service_id: str, conn, instance: str):
        self.plan, self.service, self.conn, self.instance = (
            plan,
            plan.service(service_id),
            conn,
            instance,
        )

    def _row(self, table: dict, data: dict) -> dict:
        missing = [k for k in table["key"] if data.get(k) in (None, "")]
        if missing:
            raise ValueError(f"{table['model']}: key {missing} is required")
        unknown = sorted(set(data) - {c["property"] for c in table["columns"]})
        if unknown:
            raise ValueError(f"{table['model']}: unknown properties {unknown}")
        return {
            c["property"]: to_db(c, data.get(c["property"])) for c in table["columns"]
        }

    def _json(self, table: dict, row: dict) -> dict:
        return {
            c["property"]: to_json(c, row.get(c["property"])) for c in table["columns"]
        }

    def _key_filter(self, table: dict) -> sql.Composed:
        """WHERE clause of one row: the tenant first, then the business key."""
        return sql.SQL(" AND ").join(
            sql.SQL("{} = %s").format(sql.Identifier(k))
            for k in [self.plan.tenant_column, *table["keyColumns"]]
        )

    def _select(self, table: dict, tenant: str, key_values: list, lock: bool):
        columns = sql.SQL(", ").join(
            sql.Identifier(c["column"]) for c in table["columns"]
        )
        query = sql.SQL("SELECT {}, row_version FROM {} WHERE {}").format(
            columns, _q(table["schema"], table["table"]), self._key_filter(table)
        )
        if lock:
            query += sql.SQL(" FOR UPDATE")
        return self.conn.execute(query, [tenant, *key_values]).fetchone()

    def _versions(self) -> sql.Composed | None:
        """The tombstone table, or None when the service takes part in no mutation."""
        ledger = self.service.get("mutationLedger")
        return _q(self.service["schema"], ledger["versions"]) if ledger else None

    def _next_version(self, table: dict, tenant: str, row: dict) -> int:
        """Version of a new row: above the last delete of the same key, so projections do not drop it as stale."""
        versions = self._versions()
        if versions is None:
            return 1
        last = self.conn.execute(
            sql.SQL(
                "SELECT row_version FROM {} WHERE {} = %s AND model = %s AND aggregate_id = %s FOR UPDATE"
            ).format(versions, sql.Identifier(self.plan.tenant_column)),
            (tenant, table["model"], aggregate_id(table, row)),
        ).fetchone()
        return 1 if last is None else last[0] + 1

    def _tombstone(self, table: dict, tenant: str, row: dict, version: int) -> None:
        versions = self._versions()
        if versions is None:
            return
        tenant_column = sql.Identifier(self.plan.tenant_column)
        self.conn.execute(
            sql.SQL(
                "INSERT INTO {} ({}, model, aggregate_id, row_version) VALUES (%s, %s, %s, %s) "
                "ON CONFLICT ({}, model, aggregate_id) DO UPDATE SET row_version = EXCLUDED.row_version"
            ).format(versions, tenant_column, tenant_column),
            (tenant, table["model"], aggregate_id(table, row), version),
        )

    def upsert(
        self, model: str, data: dict, correlation_id: str | None = None, *, tenant: str
    ) -> dict | None:
        """Insert or update one row of `tenant` and append its `upserted` event; returns the event (None when nothing changed)."""
        tenant = check_tenant(tenant)
        model = self.plan.model_id(self.service, model)
        table = self.plan.table(model)
        row = self._row(table, data)
        key_values = [row[k] for k in table["key"]]
        with self.conn.transaction():
            current = self._select(table, tenant, key_values, lock=True)
            target = _q(table["schema"], table["table"])
            if current is None:
                version = self._next_version(table, tenant, row)
                cols = (
                    [self.plan.tenant_column]
                    + [c["column"] for c in table["columns"]]
                    + ["row_version"]
                )
                self.conn.execute(
                    sql.SQL("INSERT INTO {} ({}) VALUES ({})").format(
                        target,
                        sql.SQL(", ").join(map(sql.Identifier, cols)),
                        sql.SQL(", ").join(sql.Placeholder() * len(cols)),
                    ),
                    [tenant]
                    + [row[c["property"]] for c in table["columns"]]
                    + [version],
                )
            else:
                existing = {
                    c["property"]: current[i] for i, c in enumerate(table["columns"])
                }
                if self._json(table, existing) == self._json(table, row):
                    return None
                assignments = sql.SQL(", ").join(
                    sql.SQL("{} = %s").format(sql.Identifier(c["column"]))
                    for c in table["columns"]
                    if c["property"] not in table["key"]
                )
                version = self.conn.execute(
                    sql.SQL(
                        "UPDATE {} SET {}, row_version = row_version + 1, updated_at = now() WHERE {} RETURNING row_version"
                    ).format(target, assignments, self._key_filter(table)),
                    [
                        row[c["property"]]
                        for c in table["columns"]
                        if c["property"] not in table["key"]
                    ]
                    + [tenant, *key_values],
                ).fetchone()[0]
            event = envelope(
                model,
                "upserted",
                self.service,
                self.instance,
                aggregate_id(table, row),
                version,
                self._json(table, row),
                correlation_id,
                tenant=tenant,
            )
            write_outbox(self.conn, self.plan, self.service, event)
        return event

    def delete(
        self,
        model: str,
        key: dict | str,
        correlation_id: str | None = None,
        *,
        tenant: str,
    ) -> dict | None:
        tenant = check_tenant(tenant)
        model = self.plan.model_id(self.service, model)
        table = self.plan.table(model)
        if not isinstance(key, dict):
            key = {table["key"][0]: key}
        key_values = [
            to_db(next(c for c in table["columns"] if c["property"] == k), key[k])
            for k in table["key"]
        ]
        with self.conn.transaction():
            current = self._select(table, tenant, key_values, lock=True)
            if current is None:
                return None
            existing = {
                c["property"]: current[i] for i, c in enumerate(table["columns"])
            }
            self.conn.execute(
                sql.SQL("DELETE FROM {} WHERE {}").format(
                    _q(table["schema"], table["table"]), self._key_filter(table)
                ),
                [tenant, *key_values],
            )
            self._tombstone(table, tenant, existing, current[-1] + 1)
            # The delete event carries the last state (join values) and a version above the last write.
            event = envelope(
                model,
                "deleted",
                self.service,
                self.instance,
                aggregate_id(table, existing),
                current[-1] + 1,
                self._json(table, existing),
                correlation_id,
                tenant=tenant,
            )
            write_outbox(self.conn, self.plan, self.service, event)
        return event

    def snapshot(
        self,
        model: str | None = None,
        correlation_id: str | None = None,
        tenant: str | None = None,
        where: tuple[str, str] | None = None,
    ) -> int:
        """Initial load / reconciliation: one `snapshot` event per current row, at the row's current version.
        Every tenant's rows are snapshotted (each event carries its own tenant) unless `tenant` narrows it to one.
        `where` (property, value) narrows one model of one tenant to the rows of one subject."""
        if tenant is not None:
            tenant = check_tenant(tenant)
        if where is not None and (model is None or tenant is None):
            # a key is only unique inside a tenant, and only a named model is known to have the property
            raise ValueError("a snapshot of one subject needs a model and a tenant")
        tables = (
            [self.plan.table(self.plan.model_id(self.service, model))]
            if model
            else self.service["tables"]
        )
        count = 0
        with self.conn.transaction():
            for table in tables:
                for owner_tenant, aggregate, version, data in self._rows(
                    table, tenant, where
                ):
                    write_outbox(
                        self.conn,
                        self.plan,
                        self.service,
                        envelope(
                            table["model"],
                            "snapshot",
                            self.service,
                            self.instance,
                            aggregate,
                            version,
                            data,
                            correlation_id,
                            tenant=owner_tenant,
                        ),
                    )
                    count += 1
        return count

    def current(
        self, model: str, *, tenant: str, where: tuple[str, str]
    ) -> list[tuple[str, int, dict]]:
        """The rows of one subject as they are now: (aggregate id, row_version, data). Writes nothing."""
        table = self.plan.table(self.plan.model_id(self.service, model))
        with self.conn.transaction():
            return [row[1:] for row in self._rows(table, check_tenant(tenant), where)]

    def _rows(self, table: dict, tenant: str | None, where: tuple[str, str] | None):
        columns = sql.SQL(", ").join(
            sql.Identifier(c["column"]) for c in table["columns"]
        )
        order = sql.SQL(", ").join(
            map(sql.Identifier, [self.plan.tenant_column, *table["keyColumns"]])
        )
        query = sql.SQL("SELECT {}, {}, row_version FROM {}").format(
            sql.Identifier(self.plan.tenant_column),
            columns,
            _q(table["schema"], table["table"]),
        )
        filters, params = [], []
        if tenant is not None:
            filters.append(
                sql.SQL("{} = %s").format(sql.Identifier(self.plan.tenant_column))
            )
            params.append(tenant)
        if where is not None:
            column = next(
                (c for c in table["columns"] if c["property"] == where[0]), None
            )
            if column is None:
                raise ValueError(f"{table['model']} has no property '{where[0]}'")
            filters.append(sql.SQL("{} = %s").format(sql.Identifier(column["column"])))
            params.append(to_db(column, where[1]))
        if filters:
            query += sql.SQL(" WHERE ") + sql.SQL(" AND ").join(filters)
        result = []
        for record in self.conn.execute(
            query + sql.SQL(" ORDER BY {}").format(order), params
        ).fetchall():
            row = {c["property"]: record[i + 1] for i, c in enumerate(table["columns"])}
            result.append(
                (
                    record[0],
                    aggregate_id(table, row),
                    record[-1],
                    self._json(table, row),
                )
            )
        return result


# ---------------------------------------------------------------------------------------------------------- migrations

HISTORY = "foundgine_schema_history"


def migrate(conn, plan: SyncPlan, service_id: str) -> list[str]:
    """Applies the generated migrations of one service once (checksummed); returns the scripts applied now."""
    service = plan.service(service_id)
    directory = plan.path.parent / "db" / service_id
    applied = []
    with conn.transaction():
        conn.execute(
            f"CREATE TABLE IF NOT EXISTS public.{HISTORY} (script varchar(255) PRIMARY KEY, checksum char(64) NOT NULL, "
            "plan_fingerprint char(64) NOT NULL, applied_at timestamptz NOT NULL DEFAULT now())"
        )
        conn.execute("SELECT pg_advisory_xact_lock(hashtext(%s))", (HISTORY,))
        for script in sorted(
            directory.glob("V*.sql"), key=lambda p: int(p.name[1:].split("__")[0])
        ):
            text = script.read_text(encoding="utf-8")
            checksum = hashlib.sha256(text.encode()).hexdigest()
            row = conn.execute(
                f"SELECT checksum FROM public.{HISTORY} WHERE script = %s",
                (script.name,),
            ).fetchone()
            if row:
                if row[0] != checksum:
                    raise RuntimeError(
                        f"{service['id']}: applied migration {script.name} was changed (checksum mismatch); "
                        "add a new V<n> migration instead"
                    )
                continue
            conn.execute(text)
            conn.execute(
                f"INSERT INTO public.{HISTORY} (script, checksum, plan_fingerprint) VALUES (%s, %s, %s)",
                (script.name, checksum, plan.fingerprint),
            )
            applied.append(script.name)
    return applied


def seed(
    plan: SyncPlan,
    service_id: str,
    conn,
    instance: str,
    definitions: Path,
    tenants: list[str] | None = None,
) -> int:
    """Writes the domain's demo rows through the owner write path, so each produces an event. domains/<domain>/data.yaml is
    tenant dev-tenant and data.<tenant>.yaml another tenant (the files the in-memory domain providers serve); `tenants`
    narrows the seed to some of them."""
    import yaml

    service = plan.service(service_id)
    if not service.get("domain"):
        return 0
    store, written = OwnerStore(plan, service_id, conn, instance), 0
    domain_dir = definitions / "domains" / service["domain"]
    data_files = tenant_data_files(domain_dir)
    if (
        not data_files
    ):  # a wrong definitions path must not look like an empty, successful seed
        raise PlanError(f"service {service_id}: no data*.yaml in {domain_dir}")
    for tenant, data_file in data_files.items():
        if tenants is not None and tenant not in tenants:
            continue
        rows = (yaml.safe_load(data_file.read_text(encoding="utf-8")) or {}).get(
            "data", {}
        )
        for table in service[
            "tables"
        ]:  # plan order: referenced tables first within a service
            for row in rows.get(table["name"], []):
                if store.upsert(table["model"], row, tenant=tenant) is not None:
                    written += 1
    return written


def dump(conn, schema: str, table: str) -> list[dict]:
    cursor = conn.execute(sql.SQL("SELECT * FROM {}").format(_q(schema, table)))
    names = [d.name for d in cursor.description]
    return [dict(zip(names, r)) for r in cursor.fetchall()]


def load_json(path: Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))
